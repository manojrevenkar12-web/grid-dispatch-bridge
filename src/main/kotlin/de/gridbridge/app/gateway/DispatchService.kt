package de.gridbridge.app.gateway

import de.gridbridge.app.commands.CommandLogEntry
import de.gridbridge.app.commands.CommandLogRepository
import de.gridbridge.app.config.GridBridgeProperties
import de.gridbridge.app.events.AckEvent
import de.gridbridge.app.events.DeviationEvent
import de.gridbridge.app.events.EventPublisher
import de.gridbridge.app.events.SetpointEvent
import de.gridbridge.app.events.TelemetryEvent
import de.gridbridge.app.schedule.ScheduleStore
import de.gridbridge.dispatch.DispatchConfig
import de.gridbridge.dispatch.Dispatcher
import de.gridbridge.dispatch.Health
import de.gridbridge.dispatch.HealthMonitor
import de.gridbridge.dispatch.InterlockDecision
import de.gridbridge.dispatch.Interlocks
import de.gridbridge.dispatch.PlantView
import de.gridbridge.iec104.CommandPhase
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

data class PlantStatus(val view: PlantView, val health: Health)

sealed interface ManualResult {
    data class Sent(val commandId: Long, val decision: InterlockDecision) : ManualResult

    data class Blocked(val decision: InterlockDecision) : ManualResult

    data class LinkDown(val plantId: String) : ManualResult
}

/**
 * The dispatch loop: every [GridBridgeProperties.Dispatch.interval] it reads telemetry, assesses
 * health, lets the dispatcher allocate the current schedule through the interlocks, sends the
 * resulting set-points, and publishes telemetry, commands and deviations. Command outcomes come
 * back asynchronously from the IEC 104 links and update the log.
 */
@Service
class DispatchService(
    private val gateway: PlantGateway,
    private val schedules: ScheduleStore,
    private val events: EventPublisher,
    private val log: CommandLogRepository,
    private val deviations: DeviationStore,
    private val props: GridBridgeProperties,
    private val meters: MeterRegistry,
    private val clock: Clock,
) {
    private val logger = LoggerFactory.getLogger(javaClass)
    private val dispatcher = Dispatcher(gateway.specs, DispatchConfig(interlocks = props.dispatch.interlocks, decisionMinutes = props.dispatch.interval.toSeconds() / 60.0))
    private val monitor = HealthMonitor()
    private val health = ConcurrentHashMap<String, Health>()
    private val lastInterrogation = AtomicLong(0)

    init {
        gateway.specs.forEach { spec ->
            health[spec.id] = Health.LINK_DOWN
            meters.gauge("gridbridge.plant.healthy", listOf(io.micrometer.core.instrument.Tag.of("plant", spec.id)), health) { h -> if (h[spec.id] == Health.OK) 1.0 else 0.0 }
        }
        meters.gauge("gridbridge.portfolio.deviation.mw", deviations) { it.lastDeviationMw }
        gateway.onCommandUpdate { spec, st ->
            val measured = gateway.view(spec).power?.value
            synchronized(monitor) { monitor.onCommand(spec.id, spec.kind, st, measured) }
            if (st.phase == CommandPhase.REJECTED || st.phase == CommandPhase.TIMED_OUT) dispatcher.invalidate(spec.id)
            meters.counter("gridbridge.commands", "plant", spec.id, "phase", st.phase.name).increment()
            log.findFirstByPlantIdAndLinkCommandIdOrderByIdDesc(spec.id, st.id)?.let { e ->
                e.phase = st.phase.name
                e.phaseReason = st.reason
                e.updatedAt = clock.instant()
                log.save(e)
            }
            events.publish(props.topics.acks, spec.id, AckEvent(spec.id, st.id, clock.instant(), st.phase.name, st.reason))
        }
    }

    fun status(): List<PlantStatus> = gateway.specs.map { PlantStatus(gateway.view(it), health[it.id] ?: Health.LINK_DOWN) }

    @Scheduled(fixedDelayString = "\${gridbridge.dispatch.interval:60s}", initialDelayString = "\${gridbridge.dispatch.initial-delay:5s}")
    fun tick() {
        val now = clock.instant()
        val ms = now.toEpochMilli()
        gateway.reconnect()
        gateway.tickCommands(ms)
        if (ms - lastInterrogation.get() >= props.dispatch.interrogationEvery.toMillis()) {
            gateway.interrogateAll()
            lastInterrogation.set(ms)
        }
        val views = gateway.specs.associate { it.id to gateway.view(it) }
        val assessed = synchronized(monitor) { views.mapValues { (_, v) -> monitor.assess(v, ms) } }
        health.putAll(assessed)
        for ((id, v) in views) {
            events.publish(props.topics.telemetry, id, TelemetryEvent(id, now, v.power?.value, v.soc?.value, v.available?.value, v.ready?.let { it.value > 0.5 }, assessed.getValue(id).name, v.power?.let { it.sourceAge(ms) / 1000 }))
        }
        val plan = schedules.current(now)
        if (plan == null) {
            logger.debug("no schedule for {}; holding all units", now)
            return
        }
        val orders = synchronized(dispatcher) { dispatcher.decide(plan, views, assessed, ms, intervalStart = ms - plan.startMillis < props.dispatch.interval.toMillis()) }
        for (order in orders) send(order.plantId, order.mw, order.mw, order.reason, "dispatcher")
        synchronized(dispatcher) {
            dispatcher.log.filter { it.atMillis == ms && it.rules.isNotEmpty() }.forEach { r -> r.rules.forEach { meters.counter("gridbridge.interlocks", "plant", r.plantId, "rule", it.name).increment() } }
        }
        val measured = views.values.sumOf { it.power?.value ?: 0.0 }
        val deviation = measured - plan.portfolioMw
        deviations.lastDeviationMw = deviation
        if (abs(deviation) >= props.dispatch.deviationAlertMw) {
            val unhealthy = assessed.filterValues { it != Health.OK }.mapValues { it.value.name }
            val record = deviations.record(now, Instant.ofEpochMilli(plan.startMillis), plan.portfolioMw, measured, unhealthy, recentInterlocks(ms))
            events.publish(props.topics.deviations, "portfolio", DeviationEvent(record.id, now, record.intervalStart, plan.portfolioMw, measured, deviation, unhealthy))
        }
    }

    /** A dispatcher's manual set-point. It goes through the same interlocks as the optimiser's. */
    fun manualSetpoint(plantId: String, mw: Double, user: String): ManualResult {
        val spec = gateway.specs.firstOrNull { it.id == plantId } ?: throw NoSuchElementException(plantId)
        val view = gateway.view(spec)
        if (!view.linkUp) return ManualResult.LinkDown(plantId)
        val h = synchronized(monitor) { monitor.assess(view, clock.millis()) }
        val decision = Interlocks.check(spec, view, h, mw, null, horizonMinutes = 15.0, rampMinutes = props.dispatch.interval.toSeconds() / 60.0, now = clock.millis())
        if (decision.blocked) return ManualResult.Blocked(decision)
        val id = send(plantId, mw, decision.allowedMw!!, "manual" + if (decision.rules.isEmpty()) "" else " (${decision.rules.joinToString(",")})", "manual:$user") ?: return ManualResult.LinkDown(plantId)
        return ManualResult.Sent(id, decision)
    }

    fun clearFrozen(plantId: String) = synchronized(monitor) { monitor.clearFrozen(plantId) }

    private fun send(plantId: String, requested: Double, mw: Double, reason: String, origin: String): Long? {
        val id = gateway.setpoint(plantId, mw)
        if (id == null) {
            dispatcher.invalidate(plantId)
            meters.counter("gridbridge.commands", "plant", plantId, "phase", "UNSENT").increment()
            return null
        }
        val now = clock.instant()
        log.save(CommandLogEntry(plantId, id, requested, mw, reason, origin, "SELECTING", null, now, now))
        events.publish(props.topics.setpoints, plantId, SetpointEvent(plantId, id, now, requested, mw, reason, origin))
        return id
    }

    private fun recentInterlocks(ms: Long): List<String> =
        synchronized(dispatcher) {
            dispatcher.log.filter { ms - it.atMillis <= 15 * 60_000 && it.rules.isNotEmpty() }.takeLast(4).map { r ->
                "${r.plantId}: ${r.rules.joinToString("+")} (asked ${"%.1f".format(r.requestedMw)}, sent ${r.sentMw?.let { "%.1f".format(it) } ?: "nothing"})"
            }
        }
}

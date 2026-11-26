package de.gridbridge.app.sim

import de.gridbridge.app.gateway.RtuDirectory
import de.gridbridge.app.schedule.ScheduleMessage
import de.gridbridge.app.schedule.ScheduleStore
import de.gridbridge.dispatch.PlantSpec
import de.gridbridge.dispatch.Portfolio
import de.gridbridge.iec104.Iec104Server
import de.gridbridge.iec104.Outstation
import de.gridbridge.lab.PlantRtu
import de.gridbridge.lab.PlantTruth
import de.gridbridge.lab.World
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.DisposableBean
import org.springframework.context.annotation.Profile
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Instant
import kotlin.math.max

/**
 * The `sim` profile: four RTU simulators on localhost TCP (random ports), driven by the lab's plant
 * physics and weather, so the service can be run and demoed end to end without a field device.
 * It also plays trading and publishes a schedule for each coming quarter hour.
 */
@Component
@Profile("sim")
class SimulatedPlants(private val schedules: ScheduleStore, private val clock: Clock) : RtuDirectory, DisposableBean {
    private val log = LoggerFactory.getLogger(javaClass)
    private val world = World(Portfolio.default, seed = 2026, days = 366)
    private val truths = Portfolio.default.associate { it.id to PlantTruth(it) }
    private val rtus = truths.mapValues { (_, t) -> PlantRtu(t) { kind -> log.warn("{}: unsafe set-point executed ({})", t.spec.id, kind) } }
    private val servers: Map<String, Iec104Server> =
        Portfolio.default.associate { spec: PlantSpec -> spec.id to Iec104Server(0, Outstation(spec.commonAddress, rtus.getValue(spec.id))).start() }

    init {
        log.info("RTU simulators listening: {}", servers.mapValues { it.value.boundPort })
    }

    override fun endpoint(plantId: String): Pair<String, Int>? = servers[plantId]?.let { "127.0.0.1" to it.boundPort }

    /** Wall-clock time mapped onto the simulated year (same day of year and time of day). */
    private fun simTime(now: Instant): Long {
        val ms = now.toEpochMilli()
        val inYear = Math.floorMod(ms - de.gridbridge.lab.YEAR_START, 365L * 24 * 3_600_000)
        return de.gridbridge.lab.YEAR_START + inYear - inYear % 60_000
    }

    @Scheduled(fixedRate = 10_000)
    fun step() {
        val now = clock.instant()
        val t = simTime(now)
        for (truth in truths.values) world.advance(truth, t)
        for ((id, server) in servers) server.publish(rtus.getValue(id).timeTagged(now.toEpochMilli()))
        publishSchedule(now)
    }

    private fun publishSchedule(now: Instant) {
        val q = 900_000L
        val ms = now.toEpochMilli()
        for (k in 0..1) {
            val start = ms - ms % q + k * q
            if (schedules.current(Instant.ofEpochMilli(start)) != null) continue
            val plan = world.plan(max(de.gridbridge.lab.YEAR_START, simTime(Instant.ofEpochMilli(start))))
            schedules.accept(ScheduleMessage(Instant.ofEpochMilli(start), plan.portfolioMw, plan.unitMw, "sim"))
        }
    }

    override fun destroy() = servers.values.forEach { it.close() }
}

package de.gridbridge.lab

import de.gridbridge.dispatch.DispatchConfig
import de.gridbridge.dispatch.Dispatcher
import de.gridbridge.dispatch.Health
import de.gridbridge.dispatch.HealthConfig
import de.gridbridge.dispatch.HealthMonitor
import de.gridbridge.dispatch.Ioa
import de.gridbridge.dispatch.IntervalPlan
import de.gridbridge.dispatch.PlantSpec
import de.gridbridge.dispatch.PlantView
import de.gridbridge.iec104.CommandPhase
import de.gridbridge.iec104.SimulatedConnection
import kotlin.math.abs

enum class Monitoring { NONE, BASIC, FULL }

/** One way of running the desk. All designs share the same world, the same plants and the same faults. */
data class Design(
    val name: String,
    val label: String,
    val polling: Boolean,
    val selectBeforeOperate: Boolean,
    val decisionEveryMinutes: Int,
    val interlocks: Boolean,
    val monitoring: Monitoring,
) {
    companion object {
        /** A 2 x 2: telemetry (5-min polling vs event-driven) x safety layer (none vs interlocks + health). */
        val all =
            listOf(
                Design("polling", "Status quo: 5-min polling, re-dispatch each poll, no interlocks", polling = true, selectBeforeOperate = false, decisionEveryMinutes = 5, interlocks = false, monitoring = Monitoring.BASIC),
                Design("event", "Event-driven telemetry, 1-min re-dispatch, no interlocks", polling = false, selectBeforeOperate = true, decisionEveryMinutes = 1, interlocks = false, monitoring = Monitoring.BASIC),
                Design("platform", "Platform: event-driven + interlocks + health", polling = false, selectBeforeOperate = true, decisionEveryMinutes = 1, interlocks = true, monitoring = Monitoring.FULL),
                Design("platform-polling", "Ablation: platform logic on 5-min polling", polling = true, selectBeforeOperate = true, decisionEveryMinutes = 1, interlocks = true, monitoring = Monitoring.FULL),
            )

        fun named(name: String) = all.first { it.name == name }
    }
}

/** Faults of one kind that were not masked, and the detection delay (minutes) of each one detected. */
data class KindStats(val faults: Int, val detectionMinutes: List<Int>)

data class Incident(val intervalStart: Long, val deviationMwh: Double, val priceEurMwh: Double, val faults: List<Fault>, val health: Map<String, Health>, val interlocks: List<String>)

data class RunResult(
    val design: String,
    val seed: Long,
    val days: Int,
    val imbalanceMwh: Double,
    val imbalanceCostEur: Double,
    val scheduledMwh: Double,
    val commandsSent: Int,
    val missedSetpoints: Int,
    val unsafeCommands: Int,
    val unsafeByKind: Map<String, Int>,
    val protectiveTrips: Int,
    val faults: Int,
    val maskedFaults: Int,
    val faultsDetected: Int,
    val detectionMinutes: List<Int>,
    val detectionByKind: Map<String, KindStats>,
    val wireKiloBytes: Double,
    val incidents: List<Incident>,
) {
    val detectedPct: Double get() = if (faults == 0) 0.0 else 100.0 * faultsDetected / faults
    val medianDetection: Double? get() = percentile(50.0)
    val p95Detection: Double? get() = percentile(95.0)

    private fun percentile(p: Double): Double? {
        if (detectionMinutes.isEmpty()) return null
        val s = detectionMinutes.sorted()
        return s[((p / 100.0) * (s.size - 1)).toInt()].toDouble()
    }
}

/**
 * Runs one design through one simulated world, minute by minute, with the full protocol stack in
 * the loop: every telemetry value and every set-point is an encoded IEC 104 APDU on a wire with
 * latency, link timers and outages.
 */
class LabRun(private val world: World, private val design: Design) {
    private val specs = world.specs
    private val truths = specs.associate { it.id to PlantTruth(it) }
    private val unsafe = HashMap<UnsafeKind, Int>()
    private val rtus = specs.associate { s -> s.id to PlantRtu(truths.getValue(s.id)) { k -> unsafe.merge(k, 1, Int::plus) } }
    private val conns =
        specs.associate { s ->
            s.id to SimulatedConnection(s.commonAddress, rtus.getValue(s.id), useSelectBeforeOperate = design.selectBeforeOperate)
        }
    private val dispatcher = Dispatcher(specs, DispatchConfig(interlocks = design.interlocks, decisionMinutes = design.decisionEveryMinutes.toDouble()))
    // Polled values carry no time tag, so their age is the poll interval: allow one missed poll.
    private val monitor = HealthMonitor(HealthConfig(basic = design.monitoring == Monitoring.BASIC, maxSourceAgeMillis = if (design.polling) 390_000 else 180_000))
    private var missed = 0
    private var sent = 0
    /** Minutes spent in each health state, per plant ("plant:STATE"). */
    val healthMinutes = java.util.TreeMap<String, Int>()

    init {
        for (s in specs) {
            val conn = conns.getValue(s.id)
            conn.centre.onCommandUpdate { st ->
                val measured = conn.centre.point(s.commonAddress, Ioa.ACTIVE_POWER)?.value
                if (design.monitoring != Monitoring.NONE) monitor.onCommand(s.id, s.kind, st, measured)
                when (st.phase) {
                    CommandPhase.REJECTED, CommandPhase.TIMED_OUT -> if (st.reason != "superseded") {
                        missed++
                        dispatcher.invalidate(s.id)
                    }
                    else -> Unit
                }
            }
        }
    }

    fun run(): RunResult {
        for (c in conns.values) c.connect(YEAR_START - MINUTE)
        stepAll(YEAR_START - MINUTE, longArrayOf(0, 50, 100, 200, 500, 1_000))
        var protective = 0
        var imbalance = 0.0
        var cost = 0.0
        var scheduled = 0.0
        var intervalEnergy = 0.0
        var plan: IntervalPlan? = null
        val pendingFaults = ArrayDeque(world.faults)
        val activeFaults = mutableListOf<Fault>()
        var detected = 0
        var faultCount = 0
        val detection = mutableListOf<Int>()
        val kindFaults = HashMap<FaultKind, Int>()
        val kindDetection = HashMap<FaultKind, MutableList<Int>>()
        val detectedSet = HashSet<Fault>()
        // A fault that starts while its plant is already flagged cannot be told apart: it is masked, not detected.
        val masked = HashSet<Fault>()
        var lastHealth: Map<String, Health> = specs.associate { it.id to Health.OK }
        val incidents = ArrayList<Incident>()
        val recentRules = ArrayDeque<String>()
        for (m in 0 until world.minutes) {
            val t = YEAR_START + m * MINUTE
            for (truth in truths.values) if (world.advance(truth, t)) protective++
            for (s in specs) conns.getValue(s.id).wire.cut = world.linkCut(s.id, t)
            for (s in specs) {
                val conn = conns.getValue(s.id)
                if (!design.polling) conn.reportSpontaneous(rtus.getValue(s.id).timeTagged(t), t)
                else if (m % 5 == 0) conn.interrogate(t)
            }
            stepAll(t, PRE_DECISION)
            // Decision.
            val now = t + 1_000
            if (m % 15 == 0) plan = world.plan(t)
            val views = specs.associate { s -> s.id to view(s) }
            val health = specs.associate { s ->
                s.id to if (design.monitoring == Monitoring.NONE) (if (views.getValue(s.id).linkUp) Health.OK else Health.LINK_DOWN) else monitor.assess(views.getValue(s.id), now)
            }
            while (pendingFaults.isNotEmpty() && pendingFaults.first().start <= t) activeFaults += pendingFaults.removeFirst().also {
                if (lastHealth.getValue(it.plantId) != Health.OK && design.monitoring != Monitoring.NONE) masked += it
                else {
                    faultCount++
                    kindFaults.merge(it.kind, 1, Int::plus)
                }
            }
            val iter = activeFaults.iterator()
            while (iter.hasNext()) {
                val f = iter.next()
                if (design.monitoring != Monitoring.NONE && f !in detectedSet && f !in masked && health.getValue(f.plantId) in SIGNALS.getValue(f.kind)) {
                    detectedSet += f
                    detected++
                    val minutes = ((t - f.start) / MINUTE).toInt()
                    detection += minutes
                    kindDetection.getOrPut(f.kind) { mutableListOf() } += minutes
                }
                if (t >= f.end) iter.remove()
            }
            lastHealth = health
            for ((id, h) in health) healthMinutes.merge("$id:${h.name}", 1, Int::plus)
            val logBefore = dispatcher.log.size
            val orders = if (m % design.decisionEveryMinutes == 0) dispatcher.decide(plan!!, views, health, now, intervalStart = m % 15 == 0) else emptyList()
            for (order in orders) {
                val spec = specs.first { it.id == order.plantId }
                val id = conns.getValue(spec.id).setpoint(Ioa.SETPOINT, order.mw.toFloat(), now)
                if (id == null) {
                    missed++
                    dispatcher.invalidate(spec.id)
                } else {
                    sent++
                }
            }
            for (i in logBefore until dispatcher.log.size) {
                val r = dispatcher.log.elementAt(i)
                if (r.rules.isNotEmpty()) recentRules.addRecent("${r.plantId}: ${r.rules.joinToString("+") { it.name }} (asked ${"%.1f".format(r.requestedMw)}, sent ${r.sentMw?.let { "%.1f".format(it) } ?: "nothing"})")
            }
            while (recentRules.size > 30) recentRules.removeFirst()
            stepAll(t, POST_DECISION)
            intervalEnergy += truths.values.sumOf { it.powerMw } / 60.0
            if (m % 15 == 14) {
                val target = plan!!.portfolioMw / 4.0
                val dev = intervalEnergy - target
                val price = world.price[m / 15]
                imbalance += abs(dev)
                cost += abs(dev) * price
                scheduled += abs(target)
                if (abs(dev) >= INCIDENT_MWH) {
                    incidents += Incident(plan.startMillis, dev, price, activeFaults.toList() + world.faults.filter { it.end in (plan.startMillis + 1)..t && it !in activeFaults }, health, recentRules.toList().takeLast(4))
                    if (incidents.size > 400) {
                        incidents.sortByDescending { abs(it.deviationMwh) * it.priceEurMwh }
                        while (incidents.size > 200) incidents.removeAt(incidents.size - 1)
                    }
                }
                intervalEnergy = 0.0
            }
        }
        incidents.sortByDescending { abs(it.deviationMwh) * it.priceEurMwh }
        return RunResult(
            design = design.name,
            seed = world.seed,
            days = world.minutes / 1440,
            imbalanceMwh = imbalance,
            imbalanceCostEur = cost,
            scheduledMwh = scheduled,
            commandsSent = sent,
            missedSetpoints = missed,
            unsafeCommands = unsafe.values.sum(),
            unsafeByKind = UnsafeKind.entries.associate { it.name to (unsafe[it] ?: 0) },
            protectiveTrips = protective,
            faults = faultCount,
            maskedFaults = masked.size,
            faultsDetected = detected,
            detectionMinutes = detection,
            detectionByKind = FaultKind.entries.associate { k -> k.name to KindStats(kindFaults[k] ?: 0, kindDetection[k].orEmpty().sorted()) },
            wireKiloBytes = conns.values.sumOf { it.wire.bytesCarried } / 1024.0,
            incidents = incidents.take(5),
        )
    }

    private fun ArrayDeque<String>.addRecent(entry: String) {
        remove(entry)
        addLast(entry)
    }

    private fun view(s: PlantSpec): PlantView {
        val c = conns.getValue(s.id)
        val ca = s.commonAddress
        return PlantView(s, c.up, c.centre.point(ca, Ioa.ACTIVE_POWER), c.centre.point(ca, Ioa.STATE_OF_CHARGE), c.centre.point(ca, Ioa.AVAILABLE_POWER), c.centre.point(ca, Ioa.READY))
    }

    private fun stepAll(t: Long, offsets: LongArray) {
        for (o in offsets) {
            for (c in conns.values) c.step(t + o)
        }
    }

    private companion object {
        /** The health states that count as detecting each fault kind; another state at the same time is a coincidence. */
        val SIGNALS =
            mapOf(
                FaultKind.LINK_CUT to setOf(Health.LINK_DOWN),
                FaultKind.FREEZE to setOf(Health.STALE, Health.FROZEN_SUSPECT),
                FaultKind.LOCAL_MODE to setOf(Health.NOT_READY, Health.COMMAND_FAILED),
                FaultKind.TRIP to setOf(Health.NOT_READY, Health.COMMAND_FAILED),
            )
        val PRE_DECISION = longArrayOf(0, 30, 60, 100, 200, 500)
        // Fine steps around the SBO round trips and just after t2 and t3 fire, so acknowledgements are
        // never late because of the step size.
        val POST_DECISION = longArrayOf(1_000, 1_030, 1_060, 1_100, 1_150, 1_200, 1_300, 1_500, 2_000, 5_000, 10_000, 10_100, 10_500, 11_000, 15_000, 20_000, 20_100, 20_500, 21_000, 30_000, 40_000, 50_000, 59_000)
        const val INCIDENT_MWH = 2.0
    }
}

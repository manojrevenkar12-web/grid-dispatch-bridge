package de.gridbridge.dispatch

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Trading's plan for one 15-minute delivery interval: the portfolio total and each unit's share. */
data class IntervalPlan(val startMillis: Long, val portfolioMw: Double, val unitMw: Map<String, Double>)

data class Order(val plantId: String, val mw: Double, val reason: String)

data class DispatchConfig(
    /** Re-allocate the portfolio gap every decision; false = send trading's unit plan at interval start and nothing else. */
    val redispatch: Boolean = true,
    val interlocks: Boolean = true,
    val minChangeMw: Double = 0.5,
    val horizonMinutes: Double = 15.0,
    val decisionMinutes: Double = 1.0,
)

/** Every decision the dispatcher took, for the command log and the desk assistant. */
data class DecisionRecord(val atMillis: Long, val plantId: String, val requestedMw: Double, val sentMw: Double?, val rules: List<InterlockRule>, val health: Health)

/**
 * Allocates the portfolio schedule to units. Renewables run at what they can do; the battery
 * takes the residual first because it is fast, hydro takes what the battery cannot. With
 * interlocks on, each unit's feasible band comes from [Interlocks] and a unit that is not healthy
 * gets no command and is planned at its last measured power.
 */
class Dispatcher(private val specs: List<PlantSpec>, private val config: DispatchConfig = DispatchConfig()) {
    private val lastSent = HashMap<String, Double>()
    private val runStates = HashMap<String, RunState>()
    val log = ArrayDeque<DecisionRecord>()

    /**
     * Run state for minimum run and down times comes from measured power, stamped with the time the
     * outstation acquired it: a command only says what was asked, not when the unit really started.
     */
    private fun trackRunState(views: Map<String, PlantView>, now: Long) {
        for (spec in specs) {
            if (spec.kind != PlantKind.HYDRO) continue
            val p = views.getValue(spec.id).power ?: continue
            val running = p.value >= Interlocks.MIN_GENERATION_MW
            val prev = runStates[spec.id]
            if (prev == null || prev.running != running) runStates[spec.id] = RunState(running, p.sourceTime ?: p.receivedAt)
        }
    }

    /** Forget what was sent, so the next decision re-sends (after a failed command or reconnect). */
    fun invalidate(plantId: String) {
        lastSent.remove(plantId)
    }

    fun decide(plan: IntervalPlan, views: Map<String, PlantView>, health: Map<String, Health>, now: Long, intervalStart: Boolean): List<Order> {
        trackRunState(views, now)
        if (!config.redispatch) {
            if (!intervalStart) return emptyList()
            return specs.map { spec ->
                val mw = if (spec.renewable) spec.maxMw else plan.unitMw[spec.id] ?: 0.0
                gate(spec, views.getValue(spec.id), health.getValue(spec.id), mw, now, "plan", force = spec.controllable)
            }.filterNotNull()
        }
        val orders = mutableListOf<Order>()
        var residual = plan.portfolioMw
        val renewables = specs.filter { it.renewable }
        val controllable = specs.filter { it.controllable }
        for (spec in renewables) {
            val v = views.getValue(spec.id)
            val measured = if (health.getValue(spec.id).usable) v.available?.value ?: v.power?.value else v.power?.value
            residual -= measured ?: plan.unitMw[spec.id] ?: 0.0
        }
        val usable = controllable.filter { health.getValue(it.id).usable }
        for (spec in controllable - usable.toSet()) residual -= views.getValue(spec.id).power?.value ?: 0.0
        // Feasible band per usable unit, battery first.
        val ordered = usable.sortedBy { if (it.kind == PlantKind.BATTERY) 0 else 1 }
        val bands = ordered.associate { it.id to band(it, views.getValue(it.id), health.getValue(it.id), now) }
        val planned = ordered.associate { it.id to (plan.unitMw[it.id] ?: 0.0).coerceIn(bands.getValue(it.id).first, bands.getValue(it.id).second) }
        var delta = residual - planned.values.sum()
        val target = HashMap(planned)
        for (spec in ordered) {
            val (lo, hi) = bands.getValue(spec.id)
            val p = target.getValue(spec.id)
            val next = (p + delta).coerceIn(lo, hi)
            delta -= next - p
            target[spec.id] = next
        }
        for (spec in ordered) {
            gate(spec, views.getValue(spec.id), health.getValue(spec.id), target.getValue(spec.id), now, "redispatch")?.let { orders += it }
        }
        if (config.interlocks) {
            for (spec in controllable - usable.toSet()) {
                val hold = Interlocks.safeHold(spec, health.getValue(spec.id), views.getValue(spec.id).linkUp, lastSent[spec.id], config.decisionMinutes) ?: continue
                lastSent[spec.id] = hold
                log.addLast(DecisionRecord(now, spec.id, hold, hold, listOf(InterlockRule.SAFE_HOLD), health.getValue(spec.id)))
                orders += Order(spec.id, hold, "safe-hold (${health.getValue(spec.id).name.lowercase()})")
            }
        }
        // Remaining surplus (delta < 0): curtail healthy renewables, largest first.
        for (spec in renewables.sortedByDescending { it.maxMw }) {
            val v = views.getValue(spec.id)
            val avail = v.available?.value ?: spec.maxMw
            val cap = if (delta < -1.0 && health.getValue(spec.id).usable) max(0.0, avail + delta).also { delta += avail - it } else spec.maxMw
            gate(spec, v, health.getValue(spec.id), cap, now, if (cap < spec.maxMw) "curtail" else "release")?.let { orders += it }
        }
        return orders
    }

    private fun band(spec: PlantSpec, view: PlantView, health: Health, now: Long): Pair<Double, Double> {
        if (!config.interlocks) return spec.minMw to spec.maxMw
        val hi = Interlocks.check(spec, view, health, spec.maxMw, runStates[spec.id], config.horizonMinutes, config.decisionMinutes, now).allowedMw ?: (view.power?.value ?: 0.0)
        val lo = Interlocks.check(spec, view, health, spec.minMw, runStates[spec.id], config.horizonMinutes, config.decisionMinutes, now).allowedMw ?: (view.power?.value ?: 0.0)
        return min(lo, hi) to max(lo, hi)
    }

    private fun gate(spec: PlantSpec, view: PlantView, health: Health, mw: Double, now: Long, reason: String, force: Boolean = false): Order? {
        val decision =
            if (config.interlocks) Interlocks.check(spec, view, health, mw, runStates[spec.id], config.horizonMinutes, config.decisionMinutes, now)
            else InterlockDecision(mw, if (view.linkUp) mw.coerceIn(spec.minMw, spec.maxMw) else null, emptyList())
        val sent = decision.allowedMw
        val prev = lastSent[spec.id]
        val send = sent != null && (force || prev == null || abs(sent - prev) >= config.minChangeMw)
        if (send || decision.rules.isNotEmpty()) {
            log.addLast(DecisionRecord(now, spec.id, mw, if (send) sent else null, decision.rules, health))
            while (log.size > 5_000) log.removeFirst()
        }
        if (!send) return null
        lastSent[spec.id] = sent!!
        return Order(spec.id, sent, reason + if (decision.rules.isEmpty()) "" else " (" + decision.rules.joinToString(",") { it.name.lowercase() } + ")")
    }
}

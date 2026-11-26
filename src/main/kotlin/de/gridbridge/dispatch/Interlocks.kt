package de.gridbridge.dispatch

import kotlin.math.max
import kotlin.math.min

enum class InterlockRule { HEALTH, LIMITS, RAMP, SOC_FLOOR, SOC_CEILING, MIN_RUN, MIN_DOWN, SAFE_HOLD }

data class InterlockDecision(val requestedMw: Double, val allowedMw: Double?, val rules: List<InterlockRule>) {
    /** null = do not send anything (hold the plant where it is). */
    val blocked: Boolean get() = allowedMw == null
    val changed: Boolean get() = allowedMw != requestedMw
}

/** Run-state bookkeeping for minimum run and down times, kept by the dispatcher from confirmed commands. */
data class RunState(val running: Boolean, val sinceMillis: Long)

/**
 * The safety layer between the optimiser and the wire. Every proposed set-point passes here; the
 * result is either a set-point that respects every limit we can verify from telemetry, or no
 * command at all. It never raises a set-point to satisfy the schedule: it only narrows.
 */
object Interlocks {
    fun check(
        spec: PlantSpec,
        view: PlantView,
        health: Health,
        requestedMw: Double,
        runState: RunState?,
        /** Energy look-ahead for the SoC band: the delivery interval. */
        horizonMinutes: Double,
        /** Time until the next decision; the ramp limit applies per decision step. */
        rampMinutes: Double,
        now: Long,
    ): InterlockDecision {
        val rules = mutableListOf<InterlockRule>()
        if (!health.usable) return InterlockDecision(requestedMw, null, listOf(InterlockRule.HEALTH))
        var mw = requestedMw
        if (mw > spec.maxMw || mw < spec.minMw) {
            mw = mw.coerceIn(spec.minMw, spec.maxMw)
            rules += InterlockRule.LIMITS
        }
        val current = view.power?.value ?: 0.0
        val maxStep = spec.rampMwPerMin * rampMinutes
        if (mw > current + maxStep || mw < current - maxStep) {
            mw = mw.coerceIn(current - maxStep, current + maxStep)
            rules += InterlockRule.RAMP
        }
        val soc = view.soc?.value
        if (soc != null && spec.energyMwh > 0) {
            val usableDown = (soc - spec.socMinPct) / 100.0 * spec.energyMwh
            val usableUp = (spec.socMaxPct - soc) / 100.0 * spec.energyMwh
            // Energy over the horizon must stay inside the band: E = P * h / 60, with losses on charge.
            val maxDischarge = max(0.0, usableDown * 60.0 / horizonMinutes)
            val maxCharge = if (spec.kind == PlantKind.BATTERY) max(0.0, usableUp * 60.0 / horizonMinutes / spec.efficiency) else Double.MAX_VALUE
            if (mw > 0 && mw > maxDischarge) {
                mw = min(mw, maxDischarge)
                rules += InterlockRule.SOC_FLOOR
            }
            if (mw < 0 && -mw > maxCharge) {
                mw = -min(-mw, maxCharge)
                rules += InterlockRule.SOC_CEILING
            }
        }
        if (runState != null && spec.kind == PlantKind.HYDRO) {
            val minutes = (now - runState.sinceMillis) / 60_000.0
            if (runState.running && mw < MIN_GENERATION_MW && minutes < spec.minRunMinutes) {
                mw = MIN_GENERATION_MW
                rules += InterlockRule.MIN_RUN
            }
            if (!runState.running && mw >= MIN_GENERATION_MW && minutes < spec.minDownMinutes) {
                mw = 0.0
                rules += InterlockRule.MIN_DOWN
            }
        }
        return InterlockDecision(requestedMw, round1(mw), rules)
    }

    /**
     * Safe hold for a battery whose data cannot be trusted (stale or frozen) while the link is up.
     * Holding means "send nothing", but the unit keeps executing its last set-point, so a battery
     * left discharging drains into its cell limit. Instead it is walked to 0 MW from the last
     * set-point we sent (the only power figure we can trust), one ramp step per decision.
     * Returns null when there is nothing to send.
     */
    fun safeHold(spec: PlantSpec, health: Health, linkUp: Boolean, lastSentMw: Double?, rampMinutes: Double): Double? {
        if (spec.kind != PlantKind.BATTERY || !linkUp) return null
        if (health != Health.STALE && health != Health.FROZEN_SUSPECT) return null
        val from = lastSentMw ?: return null
        if (from == 0.0) return null
        val step = spec.rampMwPerMin * rampMinutes
        return round1(if (from > 0) maxOf(0.0, from - step) else minOf(0.0, from + step))
    }

    /** Below this a hydro unit counts as stopped. */
    const val MIN_GENERATION_MW = 2.0

    private fun round1(x: Double): Double = Math.round(x * 10.0) / 10.0
}

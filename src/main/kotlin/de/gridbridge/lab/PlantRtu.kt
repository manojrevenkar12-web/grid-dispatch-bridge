package de.gridbridge.lab

import de.gridbridge.dispatch.Interlocks
import de.gridbridge.dispatch.Ioa
import de.gridbridge.dispatch.PlantKind
import de.gridbridge.iec104.InfoObject
import de.gridbridge.iec104.PointTable
import de.gridbridge.iec104.Quality
import java.time.Instant
import kotlin.math.abs

enum class UnsafeKind { SOC_FLOOR, SOC_CEILING, RAMP, MIN_RUN, MIN_DOWN }

/**
 * The plant controller as the outstation sees it. It reports the truth (or, while its acquisition
 * is frozen, the last values it acquired, still flagged good: the hard case) and applies
 * set-points. It is also the referee: every executed set-point is checked against the true plant
 * state, and the ones that break a limit are counted as unsafe commands.
 */
class PlantRtu(private val truth: PlantTruth, private val onUnsafe: (UnsafeKind) -> Unit) : PointTable {
    private val spec = truth.spec

    private fun values(): DoubleArray = truth.frozenValues ?: doubleArrayOf(truth.powerMw, truth.socPct, truth.availableMw)

    override fun snapshot(now: Long): List<InfoObject> = points(null)

    /** Cyclic, time-tagged report. A frozen acquisition keeps its old time tag. */
    fun timeTagged(now: Long): List<InfoObject> = points(Instant.ofEpochMilli(if (truth.frozenValues != null) truth.frozenAt else now))

    private fun points(time: Instant?): List<InfoObject> {
        val v = values()
        return buildList {
            add(InfoObject.ShortFloat(Ioa.ACTIVE_POWER, v[0].toFloat(), Quality.GOOD, time))
            if (spec.controllable) add(InfoObject.ShortFloat(Ioa.STATE_OF_CHARGE, v[1].toFloat(), Quality.GOOD, time))
            if (spec.renewable) add(InfoObject.ShortFloat(Ioa.AVAILABLE_POWER, v[2].toFloat(), Quality.GOOD, time))
            add(InfoObject.SinglePoint(Ioa.READY, truth.ready, Quality.GOOD, time))
        }
    }

    override fun isSetpoint(ioa: Int) = ioa == Ioa.SETPOINT

    override fun isSwitch(ioa: Int) = false

    override fun applySetpoint(ioa: Int, value: Float, now: Long): Boolean {
        if (!truth.ready) return false
        val mw = value.toDouble()
        when (spec.kind) {
            PlantKind.BATTERY -> {
                if (mw > 0.5 && truth.socPct <= spec.socMinPct) onUnsafe(UnsafeKind.SOC_FLOOR)
                if (mw < -0.5 && truth.socPct >= spec.socMaxPct) onUnsafe(UnsafeKind.SOC_CEILING)
                if (abs(mw - truth.powerMw) > spec.rampMwPerMin + 0.5) onUnsafe(UnsafeKind.RAMP)
            }
            PlantKind.HYDRO -> {
                val minutes = (now - truth.runSince) / MINUTE
                if (truth.running && mw < Interlocks.MIN_GENERATION_MW && minutes < spec.minRunMinutes) onUnsafe(UnsafeKind.MIN_RUN)
                if (!truth.running && mw >= Interlocks.MIN_GENERATION_MW && minutes < spec.minDownMinutes) onUnsafe(UnsafeKind.MIN_DOWN)
            }
            else -> Unit
        }
        truth.setpointMw = mw.coerceIn(spec.minMw, spec.maxMw)
        return true
    }

    override fun applySwitch(ioa: Int, on: Boolean, now: Long) = false
}

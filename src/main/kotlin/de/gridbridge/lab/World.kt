package de.gridbridge.lab

import de.gridbridge.dispatch.Interlocks
import de.gridbridge.dispatch.IntervalPlan
import de.gridbridge.dispatch.PlantKind
import de.gridbridge.dispatch.PlantSpec
import java.util.SplittableRandom
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

const val MINUTE = 60_000L
const val YEAR_START = 1_767_225_600_000L // 2026-01-01T00:00:00Z

enum class FaultKind { LINK_CUT, FREEZE, LOCAL_MODE, TRIP }

data class Fault(val plantId: String, val kind: FaultKind, val start: Long, val end: Long) {
    fun active(t: Long) = t in start until end
}

/** The truth for one plant. The dispatcher never reads this; only the RTU does. */
class PlantTruth(val spec: PlantSpec) {
    var powerMw = 0.0
    var setpointMw = if (spec.renewable) spec.maxMw else 0.0
    var socPct = if (spec.kind == PlantKind.BATTERY) 40.0 else 60.0
    var availableMw = 0.0
    /** End of a protective (battery management) trip caused by operating outside the cell limits. */
    var protectiveUntil = 0L
    var tripped = false
    var local = false
    var frozenValues: DoubleArray? = null
    var frozenAt = 0L
    var running = false
    var runSince = 0L
    var protectiveTrips = 0

    val ready: Boolean get() = !tripped && !local
}

/**
 * The simulated year: weather, trading schedule, imbalance prices and faults, all from one seed.
 * Every design is run against the same world (same seed = same weather, same faults, same luck).
 */
class World(val specs: List<PlantSpec>, val seed: Long, val days: Int = 365, val faultRate: Double = 1.0) {
    private val rnd = SplittableRandom(seed)
    val minutes = days * 24 * 60
    val end = YEAR_START + minutes * MINUTE

    /** Day-ahead forecasts and truth, per minute. */
    val windForecast = DoubleArray(minutes)
    val windTruth = DoubleArray(minutes)
    val solarForecast = DoubleArray(minutes)
    val solarTruth = DoubleArray(minutes)
    val inflowMw = DoubleArray(minutes)
    /** Imbalance price per 15-minute interval, EUR/MWh (simulated, symmetric). */
    val price = DoubleArray(minutes / 15)
    val faults: List<Fault>
    private val active = HashMap<String, Array<java.util.BitSet>>()

    init {
        val wind = specs.first { it.kind == PlantKind.WIND }
        val solar = specs.first { it.kind == PlantKind.SOLAR }
        var level = 0.45
        var err = 0.0
        var cloudF = 0.4
        var cloudErr = 0.0
        for (m in 0 until minutes) {
            val day = m / 1440
            val season = cos(2 * PI * day / 365.0) // +1 in winter
            if (m % 60 == 0) level = (level + 0.12 * (0.45 + 0.15 * season - level) + gauss(0.07)).coerceIn(0.02, 0.98)
            err = 0.997 * err + gauss(0.0045)
            windForecast[m] = wind.maxMw * level
            windTruth[m] = (wind.maxMw * (level + err)).coerceIn(0.0, wind.maxMw)
            if (m % 60 == 0) cloudF = (cloudF + 0.15 * (0.45 + 0.2 * season - cloudF) + gauss(0.08)).coerceIn(0.0, 0.95)
            cloudErr = 0.995 * cloudErr + gauss(0.006)
            val clear = clearSky(m, solar.maxMw)
            solarForecast[m] = clear * (1 - cloudF)
            solarTruth[m] = (clear * (1 - (cloudF + cloudErr).coerceIn(0.0, 1.0))).coerceIn(0.0, solar.maxMw)
            inflowMw[m] = 20.0 * (1 + 0.35 * sin(2 * PI * (day - 60) / 365.0))
        }
        for (i in price.indices) {
            val hour = (i % 96) / 4.0
            val base = 85 + 35 * sin(2 * PI * (hour - 11) / 24.0) + gauss(15.0)
            price[i] = max(5.0, if (rnd.nextDouble() < 0.02) base * (3 + 4 * rnd.nextDouble()) else base)
        }
        val list = mutableListOf<Fault>()
        fun schedule(plant: PlantSpec, kind: FaultKind, perMonth: Double, minMin: Int, maxMin: Int) {
            val ratePerMinute = perMonth * faultRate / (30.0 * 1440)
            var t = 0.0
            while (true) {
                t += -Math.log(1 - rnd.nextDouble()) / ratePerMinute
                if (t >= minutes) break
                val dur = minMin + rnd.nextInt(maxMin - minMin + 1)
                val start = YEAR_START + t.toLong() * MINUTE
                list += Fault(plant.id, kind, start, start + dur * MINUTE)
            }
        }
        for (p in specs) {
            schedule(p, FaultKind.LINK_CUT, 2.0, 5, 60)
            schedule(p, FaultKind.FREEZE, 1.0, 30, 240)
            schedule(p, FaultKind.LOCAL_MODE, 0.8, 30, 180)
            if (p.kind != PlantKind.SOLAR) schedule(p, FaultKind.TRIP, 0.5, 60, 360)
        }
        faults = list.sortedBy { it.start }
        for (p in specs) active[p.id] = Array(FaultKind.entries.size) { java.util.BitSet(minutes) }
        for (f in faults) {
            val from = minuteIndex(f.start)
            val to = min(minutes, minuteIndex(f.end))
            active.getValue(f.plantId)[f.kind.ordinal].set(from, to)
        }
    }

    fun active(plantId: String, kind: FaultKind, t: Long): Boolean {
        val m = minuteIndex(t)
        return m in 0 until minutes && active.getValue(plantId)[kind.ordinal].get(m)
    }

    private fun gauss(sigma: Double) = sigma * sqrt(-2 * Math.log(1 - rnd.nextDouble())) * cos(2 * PI * rnd.nextDouble())

    private fun clearSky(m: Int, peak: Double): Double {
        val day = m / 1440
        val hour = (m % 1440) / 60.0
        val length = 12 + 4 * -cos(2 * PI * (day + 10) / 365.0) // 8 h in December, 16 h in June
        val x = (hour - 12.5) / (length / 2)
        if (abs(x) >= 1) return 0.0
        val elevation = 0.55 + 0.45 * -cos(2 * PI * (day + 10) / 365.0)
        return peak * elevation * cos(x * PI / 2) * cos(x * PI / 2)
    }

    fun minuteIndex(t: Long) = ((t - YEAR_START) / MINUTE).toInt()

    /**
     * Trading's plan for the interval starting at [t]: the forecasts for wind and solar plus the
     * battery and hydro programme (charge at night and at the solar peak, discharge into the
     * evening peak, hydro through the day). It does not know the real state of charge.
     */
    fun plan(t: Long): IntervalPlan {
        val m = minuteIndex(t)
        val hour = (m % 1440) / 60.0
        val battery = when {
            hour >= 2 && hour < 5 -> -10.0
            hour >= 10 && hour < 12.5 -> -20.0
            hour >= 17 && hour < 19.25 -> 32.0
            else -> 0.0
        }
        // Hydro runs 16 hours a day and is planned to use the expected inflow of the day.
        val dayInflow = inflowMw[(m / 1440) * 1440 + 720]
        val hydro = if (hour >= 6 && hour < 22) Math.round(dayInflow * 1.5 * 10) / 10.0 else 0.0
        val wind = (m until m + 15).sumOf { windForecast[it] } / 15
        val solar = (m until m + 15).sumOf { solarForecast[it] } / 15
        val units = HashMap<String, Double>()
        for (s in specs) {
            units[s.id] = when (s.kind) {
                PlantKind.BATTERY -> battery
                PlantKind.HYDRO -> hydro
                PlantKind.WIND -> wind
                PlantKind.SOLAR -> solar
            }
        }
        return IntervalPlan(t, units.values.sum(), units)
    }

    /** Advance one plant by one minute of physics. Returns true when a protective trip fired. */
    fun advance(p: PlantTruth, t: Long): Boolean {
        val m = minuteIndex(t)
        val spec = p.spec
        p.tripped = active(spec.id, FaultKind.TRIP, t) || t < p.protectiveUntil
        p.local = active(spec.id, FaultKind.LOCAL_MODE, t)
        val freezing = active(spec.id, FaultKind.FREEZE, t)
        val tripped = p.tripped
        var protective = false
        when (spec.kind) {
            PlantKind.WIND, PlantKind.SOLAR -> {
                p.availableMw = if (spec.kind == PlantKind.WIND) windTruth[m] else solarTruth[m]
                p.powerMw = if (tripped) 0.0 else min(p.availableMw, p.setpointMw)
            }
            PlantKind.BATTERY -> {
                val target = if (tripped) 0.0 else p.setpointMw
                val step = 50.0 // MW per minute, physical
                var next = p.powerMw + (target - p.powerMw).coerceIn(-step, step)
                if (next > 0 && p.socPct <= 0.5) next = 0.0
                if (next < 0 && p.socPct >= 99.5) next = 0.0
                p.powerMw = next
                p.socPct += if (next >= 0) -next / 60.0 / spec.energyMwh * 100 else -next * spec.efficiency / 60.0 / spec.energyMwh * 100
                p.socPct = p.socPct.coerceIn(0.0, 100.0)
                if (!tripped && (p.socPct < 3.0 && next > 0 || p.socPct > 97.0 && next < 0)) {
                    // Battery management protects the cells: trip for two hours.
                    p.protectiveUntil = t + 120 * MINUTE
                    p.protectiveTrips++
                    p.powerMw = 0.0
                    p.setpointMw = 0.0
                    protective = true
                }
            }
            PlantKind.HYDRO -> {
                val target = if (tripped || p.socPct <= 0.5) 0.0 else p.setpointMw
                p.powerMw += (target - p.powerMw).coerceIn(-spec.rampMwPerMin, spec.rampMwPerMin)
                p.socPct += (inflowMw[m] - p.powerMw) / 60.0 / spec.energyMwh * 100
                p.socPct = p.socPct.coerceIn(0.0, 100.0)
                val nowRunning = p.powerMw >= Interlocks.MIN_GENERATION_MW
                if (nowRunning != p.running) {
                    p.running = nowRunning
                    p.runSince = t
                }
            }
        }
        if (!freezing) p.frozenValues = null
        else if (p.frozenValues == null) {
            p.frozenValues = doubleArrayOf(p.powerMw, p.socPct, p.availableMw)
            p.frozenAt = t
        }
        return protective
    }

    fun linkCut(plantId: String, t: Long): Boolean = active(plantId, FaultKind.LINK_CUT, t)
}

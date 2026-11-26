package de.gridbridge.dispatch

enum class PlantKind { BATTERY, HYDRO, WIND, SOLAR }

/**
 * Static data for one dispatchable unit. Power is in MW, positive = export to the grid; a battery
 * charges at negative power. [energyMwh] is battery capacity or usable reservoir energy.
 */
data class PlantSpec(
    val id: String,
    val kind: PlantKind,
    val commonAddress: Int,
    val maxMw: Double,
    val minMw: Double = 0.0,
    /** Grid-code power gradient the unit may be asked for, MW per minute. */
    val rampMwPerMin: Double,
    val energyMwh: Double = 0.0,
    val socMinPct: Double = 10.0,
    val socMaxPct: Double = 90.0,
    val efficiency: Double = 1.0,
    val minRunMinutes: Int = 0,
    val minDownMinutes: Int = 0,
) {
    val controllable: Boolean get() = kind == PlantKind.BATTERY || kind == PlantKind.HYDRO
    val renewable: Boolean get() = kind == PlantKind.WIND || kind == PlantKind.SOLAR
}

/** Information object addresses, the same on every plant RTU (one common address per plant). */
object Ioa {
    const val ACTIVE_POWER = 1001
    /** Battery state of charge or reservoir fill, percent. */
    const val STATE_OF_CHARGE = 1002
    /** Weather-limited available power for wind and solar, MW. */
    const val AVAILABLE_POWER = 1003
    /** Unit ready for remote control (breaker closed, remote mode, no trip). */
    const val READY = 2001
    const val SETPOINT = 6001
}

object Portfolio {
    val default: List<PlantSpec> =
        listOf(
            PlantSpec("bess-hh-01", PlantKind.BATTERY, 11, maxMw = 50.0, minMw = -50.0, rampMwPerMin = 25.0, energyMwh = 100.0, efficiency = 0.9),
            PlantSpec("hydro-01", PlantKind.HYDRO, 12, maxMw = 40.0, rampMwPerMin = 8.0, energyMwh = 2_000.0, socMinPct = 5.0, socMaxPct = 100.0, minRunMinutes = 60, minDownMinutes = 30),
            PlantSpec("wind-nord-01", PlantKind.WIND, 13, maxMw = 80.0, rampMwPerMin = 10.0),
            PlantSpec("solar-ost-01", PlantKind.SOLAR, 14, maxMw = 60.0, rampMwPerMin = 10.0),
        )
}

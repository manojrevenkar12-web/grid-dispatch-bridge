package de.gridbridge.dispatch

import de.gridbridge.iec104.CommandPhase
import de.gridbridge.iec104.CommandStatus
import de.gridbridge.iec104.PointValue
import kotlin.math.abs

enum class Health(val usable: Boolean) {
    OK(true),
    /** Link down: no telemetry and no way to command. */
    LINK_DOWN(false),
    /** Unit reports not ready (trip, local mode). */
    NOT_READY(false),
    /** Values arrive but are old by their time tag, or carry a bad quality flag. */
    STALE(false),
    /** A confirmed set-point change did not move the measured power: acquisition is suspected frozen. */
    FROZEN_SUSPECT(false),
    /** Recent command was refused or never confirmed. */
    COMMAND_FAILED(false),
}

/** What the dispatcher may know about a plant: only what the telemetry says, never the truth. */
data class PlantView(
    val spec: PlantSpec,
    val linkUp: Boolean,
    val power: PointValue?,
    val soc: PointValue?,
    val available: PointValue?,
    val ready: PointValue?,
)

data class HealthConfig(
    val maxSourceAgeMillis: Long = 180_000,
    val plausibilityStepMw: Double = 5.0,
    /** A reading acquired this long after a confirmed step must show the unit moving. */
    val plausibilitySettleMillis: Long = 90_000,
    val commandFailureHoldMillis: Long = 600_000,
    /** A frozen-acquisition suspicion expires after this, so the next command re-tests it. */
    val frozenHoldMillis: Long = 1_800_000,
    /** Basic monitoring only looks at the link and the ready flag (no age, quality or plausibility). */
    val basic: Boolean = false,
)

/**
 * Turns telemetry and command outcomes into a health state per plant. Rules are ordered from the
 * most certain (link down, unit not ready) to the most inferred (frozen acquisition).
 */
class HealthMonitor(private val config: HealthConfig = HealthConfig()) {
    private data class Expectation(val fromMw: Double, val toMw: Double, val confirmedAt: Long, val baseline: Double)

    private val expectations = HashMap<String, Expectation>()
    private val failedAt = HashMap<String, Long>()
    private val frozen = HashMap<String, Long>()

    /**
     * Record a command outcome. Only battery and hydro get a plausibility expectation: a renewable
     * set-point is a cap, so its output need not move when the cap does.
     */
    fun onCommand(plantId: String, kind: PlantKind, status: CommandStatus, measuredMw: Double?) {
        when (status.phase) {
            CommandPhase.REJECTED, CommandPhase.TIMED_OUT -> if (status.reason != "superseded") failedAt[plantId] = status.updatedAt
            CommandPhase.CONFIRMED -> {
                failedAt.remove(plantId)
                val dispatchable = kind == PlantKind.BATTERY || kind == PlantKind.HYDRO
                if (dispatchable && measuredMw != null && abs(status.value - measuredMw) >= config.plausibilityStepMw) {
                    expectations[plantId] = Expectation(measuredMw, status.value.toDouble(), status.updatedAt, measuredMw)
                }
            }
            else -> Unit
        }
    }

    fun assess(view: PlantView, now: Long): Health {
        val id = view.spec.id
        if (!view.linkUp) return Health.LINK_DOWN
        val ready = view.ready
        if (ready != null && ready.value < 0.5) return Health.NOT_READY
        if (config.basic) return Health.OK
        val power = view.power ?: return Health.STALE
        if (!power.quality.good || power.sourceAge(now) > config.maxSourceAgeMillis) return Health.STALE
        if (view.spec.kind == PlantKind.BATTERY || view.spec.kind == PlantKind.HYDRO) {
            val soc = view.soc ?: return Health.STALE
            if (!soc.quality.good || soc.sourceAge(now) > config.maxSourceAgeMillis) return Health.STALE
        }
        failedAt[id]?.let { if (now - it < config.commandFailureHoldMillis) return Health.COMMAND_FAILED else failedAt.remove(id) }
        expectations[id]?.let { e ->
            val moved = abs(power.value - e.baseline) >= 0.5 || abs(power.value - e.toMw) < 1.0
            val acquiredAt = power.sourceTime ?: power.receivedAt
            when {
                moved -> {
                    expectations.remove(id)
                    frozen.remove(id)
                }
                acquiredAt - e.confirmedAt >= config.plausibilitySettleMillis -> {
                    expectations.remove(id)
                    frozen[id] = now
                }
            }
        }
        val since = frozen[id] ?: return Health.OK
        if (now - since >= config.frozenHoldMillis) {
            frozen.remove(id)
            return Health.OK
        }
        return Health.FROZEN_SUSPECT
    }

    /** Operator or a fresh interrogation cleared the suspicion. */
    fun clearFrozen(plantId: String) {
        frozen.remove(plantId)
        expectations.remove(plantId)
    }
}

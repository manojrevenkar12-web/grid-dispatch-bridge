package de.gridbridge.app.gateway

import de.gridbridge.app.config.GridBridgeProperties
import de.gridbridge.assistant.ClaudeExplainer
import de.gridbridge.assistant.DeviationExplainer
import de.gridbridge.assistant.Explanation
import de.gridbridge.assistant.FactSheet
import de.gridbridge.assistant.TemplateExplainer
import org.springframework.stereotype.Component
import java.time.Instant
import java.util.concurrent.ConcurrentLinkedDeque
import java.util.concurrent.atomic.AtomicLong

data class DeviationRecord(
    val id: Long,
    val at: Instant,
    val intervalStart: Instant,
    val plannedMw: Double,
    val measuredMw: Double,
    val unhealthy: Map<String, String>,
    val interlocks: List<String>,
) {
    val deviationMw: Double get() = measuredMw - plannedMw

    /** Power deviation held for the rest of the quarter hour, as energy: what settlement would see if nothing changed. */
    fun facts(): FactSheet =
        FactSheet(
            intervalStart = intervalStart,
            deviationMwh = deviationMw / 4.0,
            priceEurMwh = null,
            events = unhealthy.map { (k, v) -> "$k ${v.lowercase().replace('_', ' ')}" },
            unitStates = unhealthy.mapValues { it.value.lowercase().replace('_', ' ') },
            interlocks = interlocks,
        )
}

/**
 * Recent deviations and the desk assistant that explains them. The assistant is read-only: it gets
 * a fact sheet built by code and returns text; it cannot send or change anything.
 */
@Component
class DeviationStore(props: GridBridgeProperties) {
    private val records = ConcurrentLinkedDeque<DeviationRecord>()
    private val ids = AtomicLong()
    private val explainer: DeviationExplainer =
        if (props.assistant.apiKey.isNotBlank()) ClaudeExplainer(props.assistant.apiKey, props.assistant.model) else TemplateExplainer

    @Volatile
    var lastDeviationMw: Double = 0.0

    fun record(at: Instant, intervalStart: Instant, planned: Double, measured: Double, unhealthy: Map<String, String>, interlocks: List<String>): DeviationRecord {
        val r = DeviationRecord(ids.incrementAndGet(), at, intervalStart, planned, measured, unhealthy, interlocks)
        records.addFirst(r)
        while (records.size > 500) records.removeLast()
        return r
    }

    fun recent(limit: Int): List<DeviationRecord> = records.take(limit)

    fun explain(id: Long): Explanation? = records.firstOrNull { it.id == id }?.let { explainer.explain(it.facts()) }
}

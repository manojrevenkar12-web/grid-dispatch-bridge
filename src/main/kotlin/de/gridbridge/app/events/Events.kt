package de.gridbridge.app.events

import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.kafka.core.KafkaTemplate
import org.springframework.stereotype.Component
import tools.jackson.databind.json.JsonMapper
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList

data class TelemetryEvent(val plantId: String, val at: Instant, val powerMw: Double?, val socPct: Double?, val availableMw: Double?, val ready: Boolean?, val health: String, val sourceAgeSeconds: Long?)

data class SetpointEvent(val plantId: String, val commandId: Long, val at: Instant, val requestedMw: Double, val sentMw: Double, val reason: String, val origin: String)

data class AckEvent(val plantId: String, val commandId: Long, val at: Instant, val phase: String, val reason: String?)

data class DeviationEvent(val id: Long, val at: Instant, val intervalStart: Instant, val plannedMw: Double, val measuredMw: Double, val deviationMw: Double, val unhealthy: Map<String, String>)

/** Where events go. Kafka in deployment; an in-memory list when Kafka is switched off (tests, local runs). */
interface EventPublisher {
    fun publish(topic: String, key: String, event: Any)
}

@Component
@ConditionalOnProperty("gridbridge.kafka.enabled", havingValue = "true", matchIfMissing = true)
class KafkaEventPublisher(private val kafka: KafkaTemplate<String, String>, private val json: JsonMapper) : EventPublisher {
    private val log = LoggerFactory.getLogger(javaClass)

    override fun publish(topic: String, key: String, event: Any) {
        kafka.send(topic, key, json.writeValueAsString(event)).whenComplete { _, e -> if (e != null) log.warn("publish to {} failed: {}", topic, e.message) }
    }
}

@Component
@ConditionalOnProperty("gridbridge.kafka.enabled", havingValue = "false")
class InMemoryEventPublisher : EventPublisher {
    val events = CopyOnWriteArrayList<Pair<String, Any>>()

    override fun publish(topic: String, key: String, event: Any) {
        events += topic to event
        while (events.size > 10_000) events.removeAt(0)
    }
}

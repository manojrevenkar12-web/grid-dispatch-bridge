package de.gridbridge.app.schedule

import de.gridbridge.dispatch.IntervalPlan
import de.gridbridge.dispatch.Portfolio
import org.slf4j.LoggerFactory
import org.springframework.kafka.annotation.KafkaListener
import org.springframework.stereotype.Component
import tools.jackson.databind.json.JsonMapper
import java.time.Instant
import java.util.concurrent.ConcurrentSkipListMap
import kotlin.math.abs

/** Trading's delivery schedule for one quarter-hour, as it arrives on Kafka or over REST. */
data class ScheduleMessage(val intervalStart: Instant, val portfolioMw: Double, val units: Map<String, Double>, val source: String = "trading")

class InvalidScheduleException(message: String) : RuntimeException(message)

@Component
class ScheduleStore {
    private val plans = ConcurrentSkipListMap<Long, IntervalPlan>()
    private val known = Portfolio.default.map { it.id }.toSet()

    /** Validates and stores a schedule; a later message for the same interval replaces the earlier one. */
    fun accept(msg: ScheduleMessage): IntervalPlan {
        val start = msg.intervalStart.toEpochMilli()
        if (start % QUARTER_HOUR != 0L) throw InvalidScheduleException("interval must start on a quarter hour: ${msg.intervalStart}")
        val unknown = msg.units.keys - known
        if (unknown.isNotEmpty()) throw InvalidScheduleException("unknown units: $unknown")
        if (abs(msg.units.values.sum() - msg.portfolioMw) > 0.5) throw InvalidScheduleException("unit values add up to ${msg.units.values.sum()}, not ${msg.portfolioMw}")
        val plan = IntervalPlan(start, msg.portfolioMw, msg.units)
        plans[start] = plan
        plans.headMap(start - 24 * 3_600_000L).clear()
        return plan
    }

    /** The plan for the interval containing [now], or null: without a schedule nothing is dispatched. */
    fun current(now: Instant): IntervalPlan? = plans[now.toEpochMilli() - now.toEpochMilli() % QUARTER_HOUR]

    fun upcoming(from: Instant, count: Int = 8): List<IntervalPlan> = plans.tailMap(from.toEpochMilli() - from.toEpochMilli() % QUARTER_HOUR).values.take(count)

    companion object {
        const val QUARTER_HOUR = 900_000L
    }
}

@Component
class ScheduleListener(private val store: ScheduleStore, private val json: JsonMapper) {
    private val log = LoggerFactory.getLogger(javaClass)

    @KafkaListener(topics = ["\${gridbridge.topics.schedules:gridbridge.schedules}"], groupId = "grid-dispatch-bridge", autoStartup = "\${gridbridge.kafka.enabled:true}")
    fun onSchedule(payload: String) {
        try {
            val plan = store.accept(json.readValue(payload, ScheduleMessage::class.java))
            log.info("schedule for {}: {} MW", Instant.ofEpochMilli(plan.startMillis), plan.portfolioMw)
        } catch (e: Exception) {
            // A bad message is logged and skipped; it must not block the partition.
            log.warn("rejected schedule message: {}", e.message)
        }
    }
}

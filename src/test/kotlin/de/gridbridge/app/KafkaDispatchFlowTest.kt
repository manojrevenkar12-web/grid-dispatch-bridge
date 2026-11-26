package de.gridbridge.app

import de.gridbridge.app.gateway.DispatchService
import de.gridbridge.app.schedule.ScheduleStore
import org.apache.kafka.clients.consumer.ConsumerConfig
import org.apache.kafka.clients.consumer.KafkaConsumer
import org.apache.kafka.common.serialization.StringDeserializer
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.kafka.core.KafkaTemplate
import org.springframework.kafka.test.context.EmbeddedKafka
import org.springframework.test.context.ActiveProfiles
import java.time.Duration
import java.time.Instant

/**
 * End to end with a real (embedded) Kafka broker and the RTU simulators on localhost TCP:
 * a schedule arrives on Kafka, the dispatch tick sends set-points over IEC 104, and the
 * command and telemetry events come out on their topics.
 */
@SpringBootTest(
    properties = [
        "gridbridge.kafka.enabled=true",
        "spring.kafka.bootstrap-servers=\${spring.embedded.kafka.brokers}",
        "spring.kafka.consumer.auto-offset-reset=earliest",
    ],
)
@EmbeddedKafka(partitions = 1, topics = ["gridbridge.schedules", "gridbridge.telemetry", "gridbridge.setpoint-commands", "gridbridge.command-acks", "gridbridge.deviations"])
@ActiveProfiles("test", "sim")
class KafkaDispatchFlowTest(
    @Autowired private val kafka: KafkaTemplate<String, String>,
    @Autowired private val dispatch: DispatchService,
    @Autowired private val schedules: ScheduleStore,
) {
    private fun waitFor(timeout: Duration, condition: () -> Boolean) {
        val until = System.nanoTime() + timeout.toNanos()
        while (!condition()) {
            check(System.nanoTime() < until) { "condition not met within $timeout" }
            Thread.sleep(100)
        }
    }

    @Test
    fun `schedule in, set-points over IEC 104, events out`() {
        val now = Instant.now()
        val start = Instant.ofEpochMilli(now.toEpochMilli() - now.toEpochMilli() % 900_000)
        val msg = """{"intervalStart":"$start","portfolioMw":95.0,"units":{"bess-hh-01":15.0,"hydro-01":20.0,"wind-nord-01":40.0,"solar-ost-01":20.0},"source":"test"}"""
        kafka.send("gridbridge.schedules", "portfolio", msg).get()
        waitFor(Duration.ofSeconds(20)) { schedules.current(Instant.now())?.portfolioMw == 95.0 }

        waitFor(Duration.ofSeconds(20)) {
            dispatch.tick()
            dispatch.status().count { it.view.linkUp && it.view.power != null } == 4
        }
        dispatch.tick()

        val props =
            mapOf(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG to System.getProperty("spring.embedded.kafka.brokers"),
                ConsumerConfig.GROUP_ID_CONFIG to "test-reader",
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG to "earliest",
            )
        KafkaConsumer(props, StringDeserializer(), StringDeserializer()).use { consumer ->
            consumer.subscribe(listOf("gridbridge.setpoint-commands", "gridbridge.telemetry", "gridbridge.command-acks"))
            val seen = HashMap<String, MutableList<String>>()
            waitFor(Duration.ofSeconds(30)) {
                consumer.poll(Duration.ofMillis(500)).forEach { seen.getOrPut(it.topic()) { mutableListOf() } += it.value() }
                seen.keys.containsAll(listOf("gridbridge.setpoint-commands", "gridbridge.telemetry", "gridbridge.command-acks"))
            }
            assertTrue(seen.getValue("gridbridge.setpoint-commands").any { it.contains("\"plantId\":\"bess-hh-01\"") })
            assertNotNull(seen.getValue("gridbridge.command-acks").firstOrNull { it.contains("CONFIRMED") || it.contains("TERMINATED") })
        }
    }
}

package de.gridbridge.app.config

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

@ConfigurationProperties("gridbridge")
data class GridBridgeProperties(
    /** RTU endpoint per plant id, host:port. The sim profile fills these from its own outstations. */
    val rtus: Map<String, String> = emptyMap(),
    val dispatch: Dispatch = Dispatch(),
    val topics: Topics = Topics(),
    val kafka: Kafka = Kafka(),
    val assistant: Assistant = Assistant(),
    val users: List<User> = emptyList(),
) {
    data class Dispatch(
        val interval: Duration = Duration.ofSeconds(60),
        val interlocks: Boolean = true,
        val deviationAlertMw: Double = 5.0,
        val interrogationEvery: Duration = Duration.ofMinutes(15),
    )

    data class Topics(
        val schedules: String = "gridbridge.schedules",
        val telemetry: String = "gridbridge.telemetry",
        val setpoints: String = "gridbridge.setpoint-commands",
        val acks: String = "gridbridge.command-acks",
        val deviations: String = "gridbridge.deviations",
    )

    data class Kafka(val enabled: Boolean = true, val partitions: Int = 3)

    /** The desk assistant uses the template unless an API key is configured. */
    data class Assistant(val apiKey: String = "", val model: String = "claude-sonnet-5-5")

    data class User(val name: String, val password: String, val roles: List<String>)
}

package de.gridbridge.app.config

import org.apache.kafka.clients.admin.NewTopic
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.kafka.config.TopicBuilder

@Configuration
@ConditionalOnProperty("gridbridge.kafka.enabled", havingValue = "true", matchIfMissing = true)
class KafkaTopics(private val props: GridBridgeProperties) {
    private fun topic(name: String): NewTopic = TopicBuilder.name(name).partitions(props.kafka.partitions).replicas(1).build()

    @Bean fun schedulesTopic() = topic(props.topics.schedules)

    @Bean fun telemetryTopic() = topic(props.topics.telemetry)

    @Bean fun setpointsTopic() = topic(props.topics.setpoints)

    @Bean fun acksTopic() = topic(props.topics.acks)

    @Bean fun deviationsTopic() = topic(props.topics.deviations)
}

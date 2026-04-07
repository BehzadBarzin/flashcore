// config/KafkaConsumerConfig.java
package com.flashcore.analytics.config;

import com.flashcore.analytics.dto.OrderCreatedEvent;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.listener.ContainerProperties;
import org.springframework.kafka.support.serializer.ErrorHandlingDeserializer;
import org.springframework.kafka.support.serializer.JsonDeserializer;

import java.util.HashMap;
import java.util.Map;

@Configuration
public class KafkaConsumerConfig {

    @Value("${spring.kafka.bootstrap-servers}")
    private String bootstrapServers;

    @Bean
    public ConsumerFactory<String, OrderCreatedEvent> analyticsConsumerFactory() {
        Map<String, Object> props = new HashMap<>();
        props.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
        props.put(ConsumerConfig.GROUP_ID_CONFIG, "analytics-service");

        // AUTO_OFFSET_RESET_CONFIG = "latest": on first start (no committed offset),
        // skip all existing messages and start from the newest.
        // Use "earliest" in staging environments to replay all historical events.
        // In production, "latest" is safer — replaying months of orders on first deploy
        // would flood MongoDB with inserts and delay the service coming online.
        props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "latest");

        // ENABLE_AUTO_COMMIT_CONFIG = false: we use manual acknowledgment.
        // Auto-commit runs on a timer (default 5 seconds) and commits the highest
        // offset seen, regardless of whether the message was successfully processed.
        // This creates at-most-once delivery: if the service crashes before processing
        // but after the auto-commit timer fires, the message is lost permanently.
        props.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false);

        // MAX_POLL_RECORDS_CONFIG: consume 50 records per poll.
        // Higher values increase throughput but increase memory usage per consumer
        // and lengthen the time between offset commits. 50 is a safe default;
        // tune upward if throughput tests show the consumer is falling behind.
        props.put(ConsumerConfig.MAX_POLL_RECORDS_CONFIG, 50);

        // ErrorHandlingDeserializer wraps the real deserializer and catches
        // deserialization exceptions (malformed JSON, schema mismatch).
        // Without it, a single bad message crashes the entire consumer indefinitely.
        // With it, the bad record is passed to the error handler with a
        // DeserializationException, which @RetryableTopic routes to the DLT.
        props.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG,
                ErrorHandlingDeserializer.class);
        props.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG,
                ErrorHandlingDeserializer.class);
        props.put(ErrorHandlingDeserializer.KEY_DESERIALIZER_CLASS,
                StringDeserializer.class);
        props.put(ErrorHandlingDeserializer.VALUE_DESERIALIZER_CLASS,
                JsonDeserializer.class);

        props.put(JsonDeserializer.TRUSTED_PACKAGES,
                "com.flashcore.analytics.dto,com.flashcore.order.event");
        props.put(JsonDeserializer.VALUE_DEFAULT_TYPE,
                "com.flashcore.analytics.dto.OrderCreatedEvent");

        return new DefaultKafkaConsumerFactory<>(props);
    }

    @Bean
    public ConcurrentKafkaListenerContainerFactory<String, OrderCreatedEvent>
    analyticsKafkaListenerContainerFactory() {

        ConcurrentKafkaListenerContainerFactory<String, OrderCreatedEvent> factory =
                new ConcurrentKafkaListenerContainerFactory<>();
        factory.setConsumerFactory(analyticsConsumerFactory());

        // MANUAL_IMMEDIATE: the consumer thread calls acknowledgment.acknowledge()
        // immediately after processing (not batched). The offset is committed to
        // Kafka at the next poll cycle. "Immediate" here means "on the next
        // opportunity," not "synchronously blocking the thread."
        factory.getContainerProperties()
                .setAckMode(ContainerProperties.AckMode.MANUAL_IMMEDIATE);

        // concurrency=3: 3 consumer threads (each consuming from a subset of partitions).
        // The topic should have at least 3 partitions; extra concurrency beyond
        // partition count is wasteful (idle threads).
        factory.setConcurrency(3);

        return factory;
    }
}
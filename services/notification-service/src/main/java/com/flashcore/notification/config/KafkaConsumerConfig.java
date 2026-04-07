package com.flashcore.notification.config;

import com.flashcore.notification.dto.OrderCreatedEvent;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.core.*;
import org.springframework.kafka.listener.ContainerProperties;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.support.serializer.JsonDeserializer;
import org.springframework.util.backoff.ExponentialBackOff;

import java.util.HashMap;
import java.util.Map;

@Configuration
public class KafkaConsumerConfig {

    @Value("${spring.kafka.bootstrap-servers}")
    private String bootstrapServers;

    @Value("${spring.kafka.consumer.group-id}")
    private String groupId;

    @Bean
    public ConsumerFactory<String, Object> consumerFactory() {
        Map<String, Object> props = new HashMap<>();
        props.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
        props.put(ConsumerConfig.GROUP_ID_CONFIG, groupId);
        props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        props.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false);
        props.put(ConsumerConfig.MAX_POLL_RECORDS_CONFIG, 10);
        props.put(ConsumerConfig.ISOLATION_LEVEL_CONFIG, "read_committed");
        props.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        props.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, JsonDeserializer.class);
        props.put(JsonDeserializer.TRUSTED_PACKAGES, "com.flashcore.notification.dto");
        props.put(JsonDeserializer.USE_TYPE_INFO_HEADERS, true);
        return new DefaultKafkaConsumerFactory<>(props);
    }

    // KafkaTemplate used by DeadLetterPublishingRecoverer to produce to the DLT.
    // This is a producer-side template, not related to the consumer.
    @Bean
    public KafkaTemplate<String, Object> notificationKafkaTemplate(
            ProducerFactory<String, Object> producerFactory) {
        return new KafkaTemplate<>(producerFactory);
    }

    @Bean
    public ConcurrentKafkaListenerContainerFactory<String, Object>
    kafkaListenerContainerFactory(
            KafkaTemplate<String, Object> notificationKafkaTemplate) {

        ConcurrentKafkaListenerContainerFactory<String, Object> factory =
                new ConcurrentKafkaListenerContainerFactory<>();
        factory.setConsumerFactory(consumerFactory());

        // Concurrency = number of consumer threads per listener.
        // Set to the number of partitions (3) so all partitions are processed
        // in parallel. Each thread handles one partition.
        // Setting concurrency > numPartitions wastes threads (they sit idle).
        factory.setConcurrency(3);

        // MANUAL_IMMEDIATE: offsets are committed by calling
        // Acknowledgment.acknowledge() inside the @KafkaListener method.
        // The "IMMEDIATE" part means the commit happens immediately, not
        // batched with the next poll. For low-throughput notification workloads,
        // immediate commits are fine. For high-throughput scenarios, use
        // MANUAL (batched) to reduce commit overhead.
        factory.getContainerProperties()
                .setAckMode(ContainerProperties.AckMode.MANUAL_IMMEDIATE);

        // ── Error Handler with Retry + DLT ────────────────────────────────────
        // DeadLetterPublishingRecoverer sends failed messages to a DLT topic.
        // By convention, Spring Kafka names the DLT: <original-topic>.DLT
        // e.g. order.created → order.created.DLT
        DeadLetterPublishingRecoverer recoverer =
                new DeadLetterPublishingRecoverer(notificationKafkaTemplate);

        // ExponentialBackOff: retry with exponentially increasing delays.
        // initialInterval=1000ms, multiplier=2.0 → 1s, 2s, 4s, 8s...
        // maxInterval=60000ms: cap at 60 seconds (prevents 100s+ waits).
        // maxElapsedTime=300000ms: give up after 5 minutes total retry time.
        // After exhausting retries, DeadLetterPublishingRecoverer sends
        // the message to the DLT and the consumer advances.
        ExponentialBackOff backOff = new ExponentialBackOff(1000L, 2.0);
        backOff.setMaxInterval(60_000L);
        backOff.setMaxElapsedTime(300_000L);

        DefaultErrorHandler errorHandler =
                new DefaultErrorHandler(recoverer, backOff);

        // Non-retryable exceptions: deserialization failures are permanent —
        // no amount of retrying will fix a malformed JSON payload.
        // Send them directly to DLT without any retry delay.
        errorHandler.addNotRetryableExceptions(
                org.springframework.kafka.support.serializer.DeserializationException.class,
                IllegalArgumentException.class
        );

        factory.setCommonErrorHandler(errorHandler);
        return factory;
    }
}
package com.flashcore.order.config;

import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.kafka.support.serializer.JsonSerializer;
import org.springframework.kafka.transaction.KafkaTransactionManager;

import java.util.HashMap;
import java.util.Map;

@Configuration
public class KafkaProducerConfig {

    @Value("${spring.kafka.bootstrap-servers}")
    private String bootstrapServers;

    // A unique prefix per service instance. In Kubernetes, ${HOSTNAME}
    // is the pod name (e.g. order-service-7d9f8b-xyz). Each pod gets
    // a unique transactional ID, preventing the broker from confusing
    // two instances as the same producer.
    private static final String TRANSACTIONAL_ID_PREFIX = "order-service-tx-";

    @Bean
    public ProducerFactory<String, Object> producerFactory() {
        Map<String, Object> props = new HashMap<>();
        props.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
        props.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
        props.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, JsonSerializer.class);

        // ACKS=all: the leader broker waits for ALL in-sync replicas (ISRs)
        // to acknowledge the write before returning success to the producer.
        // With 3 brokers and min.insync.replicas=2, a message is safe even
        // if one broker fails immediately after the ack.
        // ACKS=1 (default) only waits for the leader — if the leader fails
        // before replicating, the message is lost.
        props.put(ProducerConfig.ACKS_CONFIG, "all");

        // Idempotent producer: the broker assigns a producer ID and tracks
        // sequence numbers per partition. Retried messages with the same
        // sequence number are deduplicated. Required for exactly-once.
        props.put(ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG, true);

        // Maximum in-flight requests per connection.
        // Must be ≤ 5 when ENABLE_IDEMPOTENCE is true.
        // Higher values improve throughput at the cost of potentially
        // reordering messages within a partition on retry — the idempotence
        // mechanism prevents reordering up to 5 concurrent requests.
        props.put(ProducerConfig.MAX_IN_FLIGHT_REQUESTS_PER_CONNECTION, 5);

        props.put(ProducerConfig.RETRIES_CONFIG, Integer.MAX_VALUE);

        // Compression reduces Kafka network and disk I/O by ~60% for JSON payloads.
        // Snappy has excellent compression ratio vs CPU cost trade-off for JSON.
        // LZ4 is faster (lower CPU) with slightly worse compression.
        props.put(ProducerConfig.COMPRESSION_TYPE_CONFIG, "snappy");

        DefaultKafkaProducerFactory<String, Object> factory =
                new DefaultKafkaProducerFactory<>(props);

        // Setting the transactionalIdPrefix activates transactional mode.
        // The factory appends a sequence number to the prefix for each producer
        // instance, e.g. "order-service-tx-0", "order-service-tx-1".
        factory.setTransactionIdPrefix(TRANSACTIONAL_ID_PREFIX);

        return factory;
    }

    @Bean
    public KafkaTemplate<String, Object> kafkaTemplate() {
        return new KafkaTemplate<>(producerFactory());
    }

    // KafkaTransactionManager integrates Kafka transactions with Spring's
    // @Transactional. When a @Transactional method commits, this manager
    // also commits the Kafka transaction. When it rolls back, the Kafka
    // transaction is aborted — messages are never delivered to consumers.
    //
    // NOTE: KafkaTransactionManager replaces (not wraps) JpaTransactionManager
    // for methods annotated with @Transactional. For methods that need BOTH
    // DB and Kafka transactionality, use ChainedKafkaTransactionManager or
    // ensure Kafka events are published AFTER the DB transaction commits
    // (using @TransactionalEventListener).
    //
    // In our design: OrderService uses @Transactional (JpaTransactionManager)
    // for the DB write, and OrderEventPublisher uses @Transactional
    // (KafkaTransactionManager) for Kafka publish. The two are chained via
    // the event publisher being called inside the service transaction.
    @Bean
    public KafkaTransactionManager<String, Object> kafkaTransactionManager() {
        return new KafkaTransactionManager<>(producerFactory());
    }
}
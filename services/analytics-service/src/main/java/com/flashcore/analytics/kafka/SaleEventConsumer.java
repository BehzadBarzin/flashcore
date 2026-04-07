// kafka/SaleEventConsumer.java
package com.flashcore.analytics.kafka;

import com.flashcore.analytics.domain.SaleEventDocument;
import com.flashcore.analytics.dto.OrderCreatedEvent;
import com.flashcore.analytics.dto.SaleEventMessage;
import com.flashcore.analytics.repository.SaleEventRepository;
import com.flashcore.analytics.service.AnalyticsBroadcastService;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.Header;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.annotation.RetryableTopic;
import org.springframework.kafka.retrytopic.TopicSuffixingStrategy;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.retry.annotation.Backoff;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Optional;

@Component
@Slf4j
public class SaleEventConsumer {

    private final SaleEventRepository saleEventRepository;
    private final AnalyticsBroadcastService broadcastService;
    private final Counter eventsProcessedCounter;
    private final Counter eventsDuplicateCounter;
    private final Counter eventsFailedCounter;

    public SaleEventConsumer(
            SaleEventRepository saleEventRepository,
            AnalyticsBroadcastService broadcastService,
            MeterRegistry meterRegistry) {
        this.saleEventRepository = saleEventRepository;
        this.broadcastService = broadcastService;

        this.eventsProcessedCounter = Counter.builder("analytics.events.processed")
                .description("Sale events successfully persisted to MongoDB")
                .register(meterRegistry);

        // Duplicate counter tells you whether idempotency checks are firing often.
        // High duplicate rate = the upstream producer is retrying excessively,
        // which may indicate a Kafka broker instability or misconfigured acks.
        this.eventsDuplicateCounter = Counter.builder("analytics.events.duplicate")
                .description("Sale events skipped due to duplicate orderId")
                .register(meterRegistry);

        this.eventsFailedCounter = Counter.builder("analytics.events.failed")
                .description("Sale events that failed processing and were sent to DLT")
                .register(meterRegistry);
    }

    // ─────────────────────────────────────────────────────────────────
    // @RetryableTopic configures non-blocking retry with DLT.
    //
    // How it works:
    //   When this listener throws an exception, instead of blocking the partition
    //   (which would prevent any subsequent messages from being processed until
    //   the retry succeeds), Spring Kafka publishes the failed record to a
    //   retry topic: order.created-retry-0, then order.created-retry-1, etc.
    //   A separate internal consumer consumes from those retry topics with
    //   the configured backoff delay. After maxAttempts, the record goes to
    //   order.created-dlt (the Dead Letter Topic).
    //
    // Why non-blocking retries matter:
    //   Kafka partitions are ordered sequences. If you block retrying message N,
    //   messages N+1, N+2, N+3 are also blocked because they're in the same
    //   partition queue. During a flash sale with 10,000 messages/second, one
    //   transient MongoDB timeout could cause a 3-second backlog that never drains.
    //
    // attempts=4: 1 original + 3 retries before DLT.
    // backoff: 1s → 2s → 4s (multiplier=2.0).
    // ─────────────────────────────────────────────────────────────────
    @RetryableTopic(
            attempts = "4",
            backoff = @Backoff(delay = 1000, multiplier = 2.0, maxDelay = 10_000),
            topicSuffixingStrategy = TopicSuffixingStrategy.SUFFIX_WITH_INDEX_VALUE,
            // autoCreateTopics=false: topics are pre-created by the infrastructure team.
            // Auto-creation in production is dangerous — a misconfigured consumer class
            // can silently create topics with wrong partition counts or replication factors.
            autoCreateTopics = "false",
            dltTopicSuffix = "-dlt"
    )
    @KafkaListener(
            topics = "order.created",
            groupId = "analytics-service",
            // containerFactory references KafkaConsumerConfig.analyticsKafkaListenerContainerFactory
            containerFactory = "analyticsKafkaListenerContainerFactory"
    )
    public void consume(
            ConsumerRecord<String, OrderCreatedEvent> record,
            Acknowledgment acknowledgment) {

        OrderCreatedEvent event = record.value();

        log.info("Received order.created event: orderId={}, productId={}, offset={}",
                event.getOrderId(), event.getProductId(), record.offset());

        // ─── IDEMPOTENCY CHECK ─────────────────────────────────────
        // Kafka at-least-once delivery guarantees the message arrives at least once.
        // During retries or consumer restarts, the same message may arrive twice.
        // We deduplicate on orderId before persisting.
        //
        // Alternative: use MongoDB's unique index on orderId and catch
        // DuplicateKeyException — "optimistic" idempotency (write first, handle collision).
        // The findByOrderId approach is "pessimistic" (check first, then write).
        // Pessimistic is slightly safer in MongoDB because upsert with unique index
        // under high concurrency can have subtle race conditions.
        // ──────────────────────────────────────────────────────────────
        Optional<SaleEventDocument> existing = saleEventRepository
                .findByOrderId(event.getOrderId());

        if (existing.isPresent()) {
            log.debug("Duplicate event detected for orderId={}, skipping persist",
                    event.getOrderId());
            eventsDuplicateCounter.increment();
            // Acknowledge anyway — we've processed (skipped) it successfully.
            // Failing to ack here would re-deliver the message, creating a loop.
            acknowledgment.acknowledge();
            return;
        }

        // ─── EXTRACT TRACE CONTEXT FROM KAFKA HEADERS ─────────────
        // The order-service injects the W3C traceparent header into the Kafka record
        // headers when publishing. We extract it here and store it in MongoDB so that
        // a failed aggregation can be correlated with the originating order trace.
        //
        // Note: we do NOT re-activate the span here because this consumer is already
        // instrumented by the Micrometer Kafka instrumentation which reads the header
        // and creates a child span automatically via the OTel propagator.
        // Storing the traceId in the document is for ad-hoc Loki → Tempo correlation.
        // ──────────────────────────────────────────────────────────────
        String traceId = extractHeader(record, "traceparent");

        try {
            SaleEventDocument document = SaleEventDocument.builder()
                    .id(event.getOrderId())   // use orderId as MongoDB _id for uniqueness
                    .orderId(event.getOrderId())
                    .userId(event.getUserId())
                    .productId(event.getProductId())
                    .productName(event.getProductName())
                    .quantity(event.getQuantity())
                    // Convert BigDecimal dollars to long cents.
                    // BigDecimal.multiply(100).longValue() is exact for monetary values
                    // with at most 2 decimal places. Do not use doubleValue() here —
                    // 19.99 * 100 as double may yield 1998.9999999... and truncate to 1998.
                    .totalPriceCents(event.getTotalPrice()
                            .multiply(BigDecimal.valueOf(100))
                            .longValueExact())
                    .status(event.getStatus())
                    .createdAt(event.getCreatedAt() != null ? event.getCreatedAt() : Instant.now())
                    .traceId(traceId)
                    .build();

            saleEventRepository.save(document);
            eventsProcessedCounter.increment();

            log.info("Persisted sale event to MongoDB: orderId={}", event.getOrderId());

            // ─── WEBSOCKET BROADCAST ─────────────────────────────────
            // After persisting, broadcast the raw event to WebSocket subscribers.
            // The broadcast uses a separate thread pool (see AnalyticsBroadcastService)
            // so that a slow WebSocket push never delays the Kafka acknowledgment.
            // If the broadcast fails, we log but do NOT fail the consumer —
            // losing a real-time WebSocket push is acceptable; losing Kafka offset
            // progress is not.
            // ──────────────────────────────────────────────────────────
            broadcastService.broadcastSaleEvent(SaleEventMessage.builder()
                    .eventType("SALE_COMPLETED")
                    .productId(event.getProductId())
                    .productName(event.getProductName())
                    .quantity(event.getQuantity())
                    .totalPrice(event.getTotalPrice().doubleValue())
                    .occurredAt(event.getCreatedAt())
                    .build());

            // Manual acknowledgment: we commit the offset ONLY after the document
            // is saved and the broadcast is initiated. This gives at-least-once
            // semantics — if the service crashes between consume and ack, the
            // message is redelivered. The idempotency check above handles that.
            acknowledgment.acknowledge();

        } catch (ArithmeticException e) {
            // longValueExact() throws if the price has more than 2 decimal places.
            // This indicates a bug in order-service — prices should always be exact.
            // We log it, increment the failure counter, and let @RetryableTopic
            // route it to the DLT immediately (no retry helps a schema mismatch).
            log.error("Invalid price precision for orderId={}: {}",
                    event.getOrderId(), event.getTotalPrice(), e);
            eventsFailedCounter.increment();
            throw new IllegalArgumentException(
                    "Price has invalid precision for orderId: " + event.getOrderId(), e);
        } catch (Exception e) {
            log.error("Failed to process sale event orderId={}", event.getOrderId(), e);
            eventsFailedCounter.increment();
            // Re-throw triggers @RetryableTopic's retry mechanism.
            // Spring Kafka catches this and publishes the record to the retry topic.
            throw e;
        }
    }

    // Extracts a string header value from the Kafka record.
    // Kafka headers are raw byte arrays — the producer must encode them as UTF-8
    // and the consumer must decode them as UTF-8. Any other encoding causes garbled
    // trace IDs and breaks Tempo correlation.
    private String extractHeader(ConsumerRecord<?, ?> record, String headerName) {
        Header header = record.headers().lastHeader(headerName);
        if (header == null) return null;
        return new String(header.value(), StandardCharsets.UTF_8);
    }

    // ─────────────────────────────────────────────────────────────────
    // DLT HANDLER
    //
    // After 4 failed attempts, the record lands in order.created-dlt.
    // This method consumes from the DLT, logs the failure with full context,
    // and increments an alert-triggering metric.
    //
    // What to do with DLT messages in production:
    //   - Store them in a "dead_letter" MongoDB collection for human review
    //   - Send a PagerDuty alert if DLT message rate exceeds threshold
    //   - Provide an admin endpoint to replay DLT messages after fixing the bug
    //
    // We do NOT auto-retry DLT messages — that defeats the purpose. A human
    // must investigate why 4 retries failed before deciding to replay.
    // ─────────────────────────────────────────────────────────────────
    @KafkaListener(
            topics = "order.created-dlt",
            groupId = "analytics-service-dlt",
            containerFactory = "analyticsKafkaListenerContainerFactory"
    )
    public void consumeDeadLetter(
            ConsumerRecord<String, OrderCreatedEvent> record,
            Acknowledgment acknowledgment) {

        log.error("DEAD LETTER: analytics-service failed to process order event "
                        + "after all retries. orderId={}, offset={}, partition={}",
                record.value() != null ? record.value().getOrderId() : "UNKNOWN",
                record.offset(),
                record.partition());

        eventsFailedCounter.increment();
        // Acknowledge the DLT message so the offset advances.
        // Without this, the DLT consumer would re-process the same dead letter
        // on every restart, creating an infinite log spam loop.
        acknowledgment.acknowledge();
    }
}
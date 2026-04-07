package com.flashcore.notification.consumer;

import com.flashcore.notification.dto.EmailRequest;
import com.flashcore.notification.dto.OrderCreatedEvent;
import com.flashcore.notification.exception.EmailDeliveryException;
import com.flashcore.notification.service.EmailDeduplicationService;
import com.flashcore.notification.service.NotificationService;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.annotation.RetryableTopic;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.retry.annotation.Backoff;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.Map;

// The consumer class is deliberately thin — it handles Kafka mechanics
// (acknowledgment, deduplication, retries) and delegates all business
// logic (email rendering, SMTP delivery) to the service layer.
// This separation makes the consumer unit-testable without a Kafka broker.
@Slf4j
@Component
public class OrderEventConsumer {

    private final NotificationService notificationService;
    private final EmailDeduplicationService deduplicationService;
    private final Counter emailSentCounter;
    private final Counter emailSkippedCounter;
    private final Counter emailFailedCounter;

    public OrderEventConsumer(NotificationService notificationService,
                              EmailDeduplicationService deduplicationService,
                              MeterRegistry meterRegistry) {
        this.notificationService  = notificationService;
        this.deduplicationService = deduplicationService;
        this.emailSentCounter =
                Counter.builder("notification.email.sent")
                        .description("Total emails successfully sent")
                        .register(meterRegistry);
        this.emailSkippedCounter =
                Counter.builder("notification.email.skipped")
                        .description("Duplicate emails skipped via deduplication")
                        .register(meterRegistry);
        this.emailFailedCounter =
                Counter.builder("notification.email.failed")
                        .description("Emails that failed after all retries and went to DLT")
                        .register(meterRegistry);
    }

    // @KafkaListener: registers this method as a STOMP-style listener.
    //   topics: the Kafka topic to consume from.
    //   groupId: overrides the default group ID for this specific listener.
    //            Using "#{...}" SpEL allows runtime configuration.
    //   containerFactory: the bean name of the ConcurrentKafkaListenerContainerFactory.
    //
    // The Acknowledgment parameter is injected by Spring Kafka when
    // AckMode=MANUAL_IMMEDIATE. Calling ack.acknowledge() commits the offset
    // for this record. Not calling it means the offset is NOT committed and
    // the message will be redelivered on restart/rebalance.
    //
    // @RetryableTopic configures Spring Kafka's non-blocking retry mechanism.
    // Instead of blocking the consumer thread with Thread.sleep(), failed
    // messages are published to retry topics (order.created-retry-0, etc.)
    // with a delay header. A separate consumer reads retry topics and
    // re-attempts delivery after the delay. This keeps the main consumer
    // non-blocking and able to process subsequent messages.
    @RetryableTopic(
            attempts = "4",  // 1 original + 3 retries
            backoff = @Backoff(delay = 1000, multiplier = 2.0, maxDelay = 30000),
            dltTopicSuffix = ".DLT",
            // autoCreateTopics: Spring Kafka creates retry and DLT topics automatically.
            // In production, create topics with explicit replication and retention settings.
            autoCreateTopics = "true",
            topicSuffixingStrategy =
                    org.springframework.kafka.retrytopic.TopicSuffixingStrategy.SUFFIX_WITH_INDEX_VALUE
    )
    @KafkaListener(
            topics = "order.created",
            groupId = "${spring.kafka.consumer.group-id}",
            containerFactory = "kafkaListenerContainerFactory"
    )
    public void onOrderCreated(ConsumerRecord<String, OrderCreatedEvent> record,
                               Acknowledgment ack) {
        OrderCreatedEvent event = record.value();

        if (event == null) {
            log.warn("Received null event on order.created partition={} offset={}",
                    record.partition(), record.offset());
            ack.acknowledge();  // commit to advance past the null record
            return;
        }

        log.info("Consuming order.created: orderId={}, userId={}, partition={}, offset={}",
                event.orderId(), event.userId(), record.partition(), record.offset());

        // ── Deduplication check ───────────────────────────────────────────────
        // Check before any processing — skip immediately if already sent.
        // This is the first line of defence against duplicate emails on Kafka replay.
        if (deduplicationService.alreadySent("order.created", event.orderId())) {
            log.info("Duplicate order.created event skipped: orderId={}", event.orderId());
            emailSkippedCounter.increment();
            ack.acknowledge();  // commit the duplicate — we don't want it redelivered
            return;
        }

        try {
            EmailRequest emailRequest = buildOrderCreatedEmail(event);
            notificationService.sendEmail(emailRequest);

            // ── Mark as sent BEFORE committing the Kafka offset ───────────────
            // Order matters:
            //   1. Mark sent in Redis
            //   2. Commit Kafka offset
            //
            // If we commit first and then Redis write fails:
            //   → Kafka won't redeliver (offset committed)
            //   → No deduplication record exists
            //   → If somehow the message IS redelivered (topic rewind), duplicate email
            //
            // If we mark first and then the Kafka commit fails:
            //   → Redis has the record
            //   → Kafka redelivers the message
            //   → Deduplication check catches it → no duplicate email
            //   → Correct behaviour
            //
            // The first scenario (mark after commit) is worse. Mark first.
            deduplicationService.markAsSent("order.created", event.orderId());
            emailSentCounter.increment();

            // Commit the offset only after successful send + deduplication record.
            ack.acknowledge();

            log.info("order.created processed successfully: orderId={}", event.orderId());

        } catch (EmailDeliveryException ex) {
            // Do NOT acknowledge. Spring Kafka's @RetryableTopic will route
            // this message to a retry topic after the configured backoff.
            // After all retries are exhausted, it goes to order.created.DLT.
            emailFailedCounter.increment();
            log.error("Email delivery failed for orderId={}: {}",
                    event.orderId(), ex.getMessage(), ex);
            // Re-throw so @RetryableTopic's error handler intercepts it.
            throw ex;
        }
    }

    // Dead-letter topic consumer: receives messages that exhausted all retries.
    // In production: alert on-call, persist to a "failed_notifications" DB table,
    // and expose an admin endpoint to replay from the DLT after the root cause is fixed.
    @KafkaListener(
            topics = "order.created.DLT",
            groupId = "${spring.kafka.consumer.group-id}-dlt",
            containerFactory = "kafkaListenerContainerFactory"
    )
    public void onOrderCreatedDlt(ConsumerRecord<String, OrderCreatedEvent> record,
                                  Acknowledgment ack) {
        OrderCreatedEvent event = record.value();
        log.error("Message in DLT — manual intervention required: " +
                        "orderId={}, userId={}, retryCount={}",
                event != null ? event.orderId() : "null",
                event != null ? event.userId() : "null",
                record.headers().lastHeader("kafka_dlt-original-offset"));

        // In production: persist to failed_notifications table and alert PagerDuty.
        // For this tutorial: just acknowledge to advance past the DLT message.
        ack.acknowledge();
    }

    private EmailRequest buildOrderCreatedEmail(OrderCreatedEvent event) {
        String subject = String.format("Your FlashCore order #%d has been received!",
                event.orderId());

        Map<String, Object> model = Map.of(
                "orderId",    event.orderId(),
                "userId",     event.userId(),
                "productId",  event.productId(),
                "quantity",   event.quantity(),
                "totalPrice", event.totalPrice(),
                "createdAt",  event.createdAt()
        );

        return new EmailRequest(event.userEmail(), subject, "order-created", model);
    }
}
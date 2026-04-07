package com.flashcore.order.service;

import com.flashcore.order.dto.OrderCreatedEvent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.concurrent.CompletableFuture;

@Slf4j
@Component
@RequiredArgsConstructor
public class OrderEventPublisher {

    private final KafkaTemplate<String, Object> kafkaTemplate;

    public static final String ORDER_CREATED_TOPIC = "order.created";

    // @Transactional("kafkaTransactionManager") uses the Kafka transaction manager
    // specifically. This method wraps the kafkaTemplate.send() call in a Kafka
    // transaction — the message is not visible to consumers until this method
    // returns and the transaction commits.
    //
    // The Kafka transaction is separate from the JPA transaction in OrderService.
    // They are coordinated by chaining: OrderService calls this method inside its
    // JPA transaction. If the JPA commit fails, OrderService never calls this method.
    // If this method's Kafka transaction fails, it throws an exception which bubbles
    // up through OrderService and causes the JPA transaction to roll back.
    // This achieves "best-effort atomicity" — not true 2PC, but covers the common cases.
    @Transactional("kafkaTransactionManager")
    public void publishOrderCreated(OrderCreatedEvent event) {
        // The message key is the userId as a String.
        // Kafka routes messages with the same key to the same partition.
        // All events for a given user are on the same partition → ordered delivery
        // for that user's events → notification-service processes them in sequence.
        String messageKey = String.valueOf(event.userId());

        CompletableFuture<SendResult<String, Object>> future =
                kafkaTemplate.send(ORDER_CREATED_TOPIC, messageKey, event);

        // Add a callback to log delivery confirmation or failure.
        // This does NOT block the calling thread — it fires when the broker acks.
        future.whenComplete((result, ex) -> {
            if (ex == null) {
                log.info("Order event published: orderId={}, partition={}, offset={}",
                        event.orderId(),
                        result.getRecordMetadata().partition(),
                        result.getRecordMetadata().offset());
            } else {
                // This will not be reached for transactional sends that fail —
                // those throw immediately from kafkaTemplate.send(). This handles
                // the case where the message was accepted by the broker but the
                // ack timed out.
                log.error("Failed to deliver order event for orderId={}: {}",
                        event.orderId(), ex.getMessage(), ex);
            }
        });
    }
}
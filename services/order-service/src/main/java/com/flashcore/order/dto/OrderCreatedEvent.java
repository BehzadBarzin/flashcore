package com.flashcore.order.dto;

import java.math.BigDecimal;
import java.time.Instant;

// This record is serialized to JSON and sent to the order.created Kafka topic.
// It is a public contract: notification-service and analytics-service depend
// on these fields. Never remove or rename fields without versioning the schema.
// Add new optional fields; never change existing ones.
public record OrderCreatedEvent(
        Long orderId,
        Long userId,
        Long productId,
        int quantity,
        BigDecimal totalPrice,
        String userEmail,    // included so notification-service doesn't need to call auth-service
        Instant createdAt
) {}
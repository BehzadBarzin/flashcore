package com.flashcore.notification.dto;

import java.math.BigDecimal;
import java.time.Instant;

// This record mirrors the OrderCreatedEvent in order-service exactly.
// They are kept as separate classes (not a shared library) to prevent
// tight coupling between services at the build level. If order-service
// adds a new field, notification-service simply ignores it until it's ready.
// A shared library forces both services to release simultaneously.
public record OrderCreatedEvent(
        Long orderId,
        Long userId,
        Long productId,
        int quantity,
        BigDecimal totalPrice,
        String userEmail,
        Instant createdAt
) {}
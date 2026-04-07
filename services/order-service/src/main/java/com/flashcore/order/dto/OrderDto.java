package com.flashcore.order.dto;

import com.flashcore.order.domain.Order.OrderStatus;
import java.math.BigDecimal;
import java.time.Instant;

public record OrderDto(
        Long id,
        Long userId,
        Long productId,
        int quantity,
        BigDecimal unitPrice,
        BigDecimal totalPrice,
        OrderStatus status,
        Instant createdAt,
        Instant expiresAt
) {}
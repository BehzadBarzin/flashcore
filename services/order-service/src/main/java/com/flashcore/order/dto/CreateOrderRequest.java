package com.flashcore.order.dto;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record CreateOrderRequest(
        @NotNull
        Long productId,

        @NotNull
        @Min(value = 1, message = "Must order at least 1 unit")
        Integer quantity,

        // The idempotency key is client-generated (UUID). It must be unique
        // per intended operation. The client includes this in every retry of
        // the same request. The server deduplicates on this key.
        @NotBlank
        @Size(min = 16, max = 64, message = "Idempotency key must be 16–64 characters")
        String idempotencyKey
) {}
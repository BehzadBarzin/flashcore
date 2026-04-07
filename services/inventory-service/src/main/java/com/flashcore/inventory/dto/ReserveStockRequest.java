package com.flashcore.inventory.dto;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

public record ReserveStockRequest(
        @NotNull
        Long productId,

        @NotNull
        @Min(value = 1, message = "Must reserve at least 1 unit")
        Integer quantity,

        // orderId is used as part of the idempotency key for reservations.
        // The same orderId + productId combination must produce the same result
        // even if the request is replayed (e.g. due to a network retry).
        @NotNull
        String orderId
) {}
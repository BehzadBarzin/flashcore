package com.flashcore.inventory.dto;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

public record StockUpdateRequest(
        @NotNull
        @Min(value = 1, message = "Stock quantity must be at least 1")
        Integer quantity
) {}
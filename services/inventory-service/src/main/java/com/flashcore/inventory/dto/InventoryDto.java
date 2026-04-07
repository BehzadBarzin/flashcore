package com.flashcore.inventory.dto;

import java.time.Instant;

public record InventoryDto(
        Long id,
        Long productId,
        int availableStock,
        int reservedStock,
        int totalStock,
        Instant updatedAt
) {}
package com.flashcore.inventory.dto;

import lombok.Builder;

import java.math.BigDecimal;
import java.time.Instant;

// Record would be cleaner here, but Lombok @Builder on records requires
// Java 16+ features that don't compose well with MapStruct 1.5.
// Using a regular class with @Builder is more compatible.
@Builder
public record ProductDto(
        Long id,
        String name,
        String description,
        String sku,
        BigDecimal price,
        BigDecimal flashSalePrice,
        boolean flashSaleActive,
        Long categoryId,
        boolean active,
        String imageUrl,
        Instant createdAt,
        Instant updatedAt
) {}
package com.flashcore.inventory.dto;

import jakarta.validation.constraints.*;
import lombok.Builder;

import java.math.BigDecimal;

// All fields are nullable — a null value means "do not update this field."
// This is a partial update (PATCH semantics) pattern.
// MapStruct handles null-skipping via @BeanMapping(nullValuePropertyMappingStrategy
// = NullValuePropertyMappingStrategy.IGNORE).
@Builder
public record UpdateProductRequest(

        @Size(max = 200)
        String name,

        String description,

        @DecimalMin(value = "0.01")
        @Digits(integer = 10, fraction = 2)
        BigDecimal price,

        @DecimalMin(value = "0.01")
        @Digits(integer = 10, fraction = 2)
        BigDecimal flashSalePrice,

        Boolean flashSaleActive,

        Boolean active,

        String imageUrl
) {}
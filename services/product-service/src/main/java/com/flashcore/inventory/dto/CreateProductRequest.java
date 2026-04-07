package com.flashcore.inventory.dto;

import jakarta.validation.constraints.*;
import lombok.Builder;

import java.math.BigDecimal;

@Builder
public record CreateProductRequest(

        @NotBlank(message = "Product name is required")
        @Size(max = 200)
        String name,

        @NotBlank(message = "Description is required")
        String description,

        @NotBlank(message = "SKU is required")
        @Size(max = 50)
        @Pattern(regexp = "^[A-Z0-9\\\\-]+$",
                message = "SKU must contain only uppercase letters, digits, and hyphens")
        String sku,

        @NotNull(message = "Price is required")
        @DecimalMin(value = "0.01", message = "Price must be positive")
        @Digits(integer = 10, fraction = 2)
        BigDecimal price,

        @NotNull(message = "Category ID is required")
        @Positive
        Long categoryId,

        String imageUrl
) {}
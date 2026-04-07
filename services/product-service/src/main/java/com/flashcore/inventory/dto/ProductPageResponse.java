package com.flashcore.inventory.dto;

import java.util.List;

// A typed page wrapper — Spring's Page<T> is not suitable for serialization
// because it contains internal Spring Data metadata that pollutes the JSON response.
// This DTO controls exactly what the client receives.
public record ProductPageResponse(
        List<ProductDto> content,
        int page,
        int size,
        long totalElements,
        int totalPages,
        boolean last
) {
    /**
     * Factory method for an empty page response, useful when no products are found.
     * @return An empty ProductPageResponse with default pagination values.
     */
    public static ProductPageResponse empty() {
        return new ProductPageResponse(List.of(), 0, 0, 0, 0, true);
    }
}
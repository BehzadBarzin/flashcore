package com.flashcore.inventory.exception;

// RuntimeException (unchecked) — Spring's @Transactional rolls back on
// unchecked exceptions by default. A checked exception would require the
// caller to catch it, which breaks clean service layer code.
public class ProductNotFoundException extends RuntimeException {

    private final Long productId;

    public ProductNotFoundException(Long productId) {
        super("Product not found with id: " + productId);
        this.productId = productId;
    }

    public ProductNotFoundException(String sku) {
        super("Product not found with SKU: " + sku);
        this.productId = null;
    }

    public Long getProductId() {
        return productId;
    }
}
package com.flashcore.inventory.dto;

// This record is serialized to JSON and broadcast over WebSocket to all
// browser clients subscribed to /topic/inventory/{productId}.
// Keep this small — it is sent on every stock change.
// Do NOT include full product details here; clients can fetch those separately.
public record InventoryBroadcastMessage(
        Long productId,
        int availableStock,
        boolean inStock,
        long timestamp
) {
    public static InventoryBroadcastMessage from(Long productId, int availableStock) {
        return new InventoryBroadcastMessage(
                productId,
                availableStock,
                availableStock > 0,
                System.currentTimeMillis()
        );
    }
}
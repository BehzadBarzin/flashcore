// dto/SaleEventMessage.java
// The WebSocket message pushed to /topic/analytics/sales.
// This is distinct from SaleStatDto because WebSocket messages are
// push-oriented (one event per sale) while SaleStatDto is pull-oriented
// (an aggregated window snapshot). Never conflate the two; their schemas
// evolve independently.
package com.flashcore.analytics.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SaleEventMessage {
    private String eventType;     // always "SALE_COMPLETED"
    private String productId;
    private String productName;
    private int quantity;
    private double totalPrice;    // in dollars
    private Instant occurredAt;
}
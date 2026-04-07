// dto/OrderCreatedEvent.java
// This mirrors the event published by order-service to Kafka.
// It must remain in sync with OrderCreatedEvent in order-service.
// In a real production system, share via a common events library
// published to an internal Maven repository — copying and diverging
// event DTOs across services is a maintenance footgun.
package com.flashcore.analytics.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.Instant;

// @JsonIgnoreProperties(ignoreUnknown = true): if order-service adds new fields
// to the event, this consumer silently ignores them instead of throwing
// UnrecognizedPropertyException. This is the correct approach for event consumers
// that don't own the schema — always be liberal in what you accept.
@JsonIgnoreProperties(ignoreUnknown = true)
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class OrderCreatedEvent {
    private String orderId;
    private String userId;
    private String productId;
    private String productName;
    private int quantity;
    private BigDecimal totalPrice;
    private String status;
    private Instant createdAt;
}
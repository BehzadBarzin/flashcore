package com.flashcore.order.domain;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import java.math.BigDecimal;
import java.time.Instant;

@Entity
@Table(name = "orders")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class Order {

    @Id
    @GeneratedValue(strategy = GenerationType.SEQUENCE, generator = "order_seq")
    @SequenceGenerator(name = "order_seq",
            sequenceName = "order_id_seq",
            allocationSize = 50)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(name = "product_id", nullable = false)
    private Long productId;

    @Column(nullable = false)
    private int quantity;

    @Column(name = "unit_price", nullable = false, precision = 12, scale = 2)
    private BigDecimal unitPrice;

    @Column(name = "total_price", nullable = false, precision = 12, scale = 2)
    private BigDecimal totalPrice;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30)
    private OrderStatus status;

    // The idempotency key submitted by the client. Stored on the order so
    // that if the Redis idempotency cache is cleared (restart, eviction),
    // a duplicate check can still be performed via DB lookup.
    @Column(name = "idempotency_key", nullable = false, unique = true, length = 64)
    private String idempotencyKey;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @UpdateTimestamp
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    // PENDING orders expire after 15 minutes if payment is not confirmed.
    // The @Scheduled expiry job queries this column to find and cancel stale orders.
    @Column(name = "expires_at")
    private Instant expiresAt;

    @Version
    private Long version;

    public enum OrderStatus {
        PENDING,      // created, awaiting payment
        CONFIRMED,    // payment successful, inventory confirmed
        CANCELLED,    // payment failed or user cancelled
        EXPIRED       // PENDING for too long — auto-cancelled by scheduler
    }
}
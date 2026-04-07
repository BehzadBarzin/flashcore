package com.flashcore.inventory.domain;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import java.io.Serial;
import java.io.Serializable;
import java.math.BigDecimal;
import java.time.Instant;

// Serializable is required because this entity will be stored in Redis by value.
// Jackson serializes it to JSON (not Java serialization), but the interface
// is still required by Redisson's Spring Cache integration.
@Entity
@Table(
        name = "products",
        indexes = {
                // Composite index for the most common list query:
                // "active products in a category, sorted by price."
                // The order (category_id, active, price) matches the WHERE + ORDER BY
                // clause in ProductRepository.findByCategoryIdAndActive().
                // An index on (active) alone would be low-selectivity and mostly useless.
                @Index(name = "idx_products_category_active_price",
                        columnList = "category_id, active, price"),

                // Unique index on SKU prevents duplicate entries at the DB level,
                // not just the application level. Application-level uniqueness checks
                // have a race condition (two threads both check → both insert).
                // A DB unique constraint eliminates the race.
                @Index(name = "idx_products_sku_unique",
                        columnList = "sku",
                        unique = true)
        }
)
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
@ToString(exclude = {"searchVector"}) // exclude to avoid printing binary data
public class Product implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    @Id
    @GeneratedValue(strategy = GenerationType.SEQUENCE,
            generator = "product_seq")
    @SequenceGenerator(name = "product_seq",
            sequenceName = "product_id_seq",
            allocationSize = 50)  // pre-allocate 50 IDs per batch;
    // reduces DB round-trips for bulk inserts
    private Long id;

    @Column(nullable = false, length = 200)
    private String name;

    // TEXT in PostgreSQL is equivalent to VARCHAR with no length limit.
    // Using columnDefinition prevents Hibernate from defaulting to VARCHAR(255).
    @Column(nullable = false, columnDefinition = "TEXT")
    private String description;

    @Column(nullable = false, unique = true, length = 50)
    private String sku;

    // BigDecimal for monetary values — NEVER use float or double for money.
    // IEEE 754 floating-point cannot represent 0.10 exactly, so
    // (0.10 + 0.20) == 0.30 is FALSE in float arithmetic.
    // BigDecimal is exact, at the cost of slightly more memory and slower math.
    @Column(nullable = false, precision = 12, scale = 2)
    private BigDecimal price;

    // Flash sale price — null means no active sale.
    // Keeping this on the Product entity (vs a separate FlashSale entity) is a
    // deliberate denormalization for read performance: one DB row contains
    // everything the storefront needs to render a product card.
    @Column(precision = 12, scale = 2)
    private BigDecimal flashSalePrice;

    @Column(name = "flash_sale_active")
    private boolean flashSaleActive = false;

    @Column(name = "category_id", nullable = false)
    private Long categoryId;

    @Column(nullable = false)
    private boolean active = true;

    @Column(name = "image_url", length = 500)
    private String imageUrl;

    // The tsvector column is maintained by a PostgreSQL trigger defined in
    // the Liquibase migration. We map it here as read-only (insertable=false,
    // updatable=false) so Hibernate knows it exists but never tries to write it.
    // Hibernate would otherwise generate INSERT/UPDATE statements that include
    // this column, which would conflict with the trigger.
    @Column(name = "search_vector",
            columnDefinition = "tsvector",
            insertable = false,
            updatable = false)
    private String searchVector;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @UpdateTimestamp
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    // @Version enables optimistic locking for product updates.
    // If two admins simultaneously edit the same product, the second
    // save will throw OptimisticLockException instead of silently
    // overwriting the first save. Required for any entity that can be
    // concurrently modified.
    @Version
    private Long version;
}
package com.flashcore.inventory.domain;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.UpdateTimestamp;

import java.time.Instant;

@Entity
@Table(
        name = "inventory",
        indexes = {
                @Index(name = "idx_inventory_product_id",
                        columnList = "product_id",
                        unique = true)
        }
)
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class Inventory {

    @Id
    @GeneratedValue(strategy = GenerationType.SEQUENCE, generator = "inventory_seq")
    @SequenceGenerator(name = "inventory_seq",
            sequenceName = "inventory_id_seq",
            allocationSize = 50)
    private Long id;

    @Column(name = "product_id", nullable = false, unique = true)
    private Long productId;

    @Column(name = "available_stock", nullable = false)
    private int availableStock;

    @Column(name = "reserved_stock", nullable = false)
    private int reservedStock;

    @Column(name = "total_stock", nullable = false)
    private int totalStock;

    @UpdateTimestamp
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    // @Version enables optimistic locking as a SECONDARY safety net.
    // The primary protection is the Redis lock + pessimistic DB lock.
    // @Version here defends against the case where the inventory record
    // is mutated outside the normal reserve/release flow (e.g. a batch
    // stock adjustment and a purchase arriving simultaneously on different
    // code paths that bypass the Redis lock).
    @Version
    private Long version;

    // Domain helper: reserve N units.
    // Keeping this logic on the entity (not the service) means the invariant
    // check (availableStock >= quantity) is always enforced regardless of
    // which service method calls it. Logic in the service layer can be
    // bypassed by calling save() directly; entity methods cannot.
    public void reserve(int quantity) {
        if (availableStock < quantity) {
            throw new IllegalStateException(
                    String.format("Cannot reserve %d units: only %d available for product %d",
                            quantity, availableStock, productId)
            );
        }
        this.availableStock -= quantity;
        this.reservedStock  += quantity;
    }

    // Release reserved stock back to available (order cancelled / payment failed).
    public void release(int quantity) {
        if (reservedStock < quantity) {
            throw new IllegalStateException(
                    String.format("Cannot release %d units: only %d reserved for product %d",
                            quantity, reservedStock, productId)
            );
        }
        this.reservedStock  -= quantity;
        this.availableStock += quantity;
    }

    // Confirm a reservation: move from reserved to sold (reduce total).
    // Called when payment is confirmed and the order is finalized.
    public void confirm(int quantity) {
        if (reservedStock < quantity) {
            throw new IllegalStateException(
                    String.format("Cannot confirm %d units: only %d reserved for product %d",
                            quantity, reservedStock, productId)
            );
        }
        this.reservedStock -= quantity;
        this.totalStock    -= quantity;
    }

    // Restock: add units (used by admin stock management).
    public void addStock(int quantity) {
        this.availableStock += quantity;
        this.totalStock     += quantity;
    }
}
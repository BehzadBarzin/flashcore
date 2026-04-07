package com.flashcore.inventory.repository;

import com.flashcore.inventory.domain.Inventory;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Optional;

@Repository
public interface InventoryRepository extends JpaRepository<Inventory, Long> {

    // Standard read — no lock. Used for display purposes (GET /inventory/{productId})
    // where stale reads are acceptable (the UI shows approximate counts anyway).
    Optional<Inventory> findByProductId(Long productId);

    // Pessimistic write lock: translates to SELECT ... FOR UPDATE.
    // Calling this method within a @Transactional boundary acquires an
    // exclusive row lock that is held until the transaction commits or rolls back.
    //
    // IMPORTANT: this query MUST be called within an active @Transactional context.
    // If called outside a transaction, Spring opens and immediately closes a
    // transaction around just the SELECT, releasing the lock before the caller
    // can do anything useful with it — making the lock completely ineffective.
    // The @Transactional annotation on InventoryService.reserveStock() is what
    // keeps this lock alive through the entire reserve-update-commit cycle.
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT i FROM Inventory i WHERE i.productId = :productId")
    Optional<Inventory> findByProductIdForUpdate(@Param("productId") Long productId);

    // Pessimistic read lock: SELECT ... FOR SHARE.
    // Multiple readers can hold this simultaneously, but a writer (FOR UPDATE)
    // is blocked until all share locks are released. Used for consistent reads
    // during stock validation without blocking other readers.
    @Lock(LockModeType.PESSIMISTIC_READ)
    @Query("SELECT i FROM Inventory i WHERE i.productId = :productId")
    Optional<Inventory> findByProductIdForShare(@Param("productId") Long productId);

    boolean existsByProductId(Long productId);
}
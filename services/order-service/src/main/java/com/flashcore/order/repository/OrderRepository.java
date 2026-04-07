package com.flashcore.order.repository;

import com.flashcore.order.domain.Order;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

@Repository
public interface OrderRepository extends JpaRepository<Order, Long> {

    // All orders for a user — this query always runs on the correct shard
    // because the ShardKeyAspect sets ShardContext based on userId BEFORE
    // this query is executed. The routing DataSource then connects to the
    // right shard transparently.
    Page<Order> findByUserIdOrderByCreatedAtDesc(Long userId, Pageable pageable);

    Optional<Order> findByIdAndUserId(Long id, Long userId);

    Optional<Order> findByIdempotencyKey(String idempotencyKey);

    // Bulk update for the expiry scheduler.
    // @Modifying tells Spring Data JPA this is a DML statement (not a SELECT).
    // Without @Modifying, Spring JPA would try to map the return value to a
    // list of entities instead of a row count.
    // clearAutomatically = true clears the first-level (session) cache after
    // the UPDATE, preventing stale entity reads from the cache.
    @Modifying(clearAutomatically = true)
    @Query("""
        UPDATE Order o SET o.status = 'EXPIRED', o.updatedAt = :now
        WHERE o.status = 'PENDING'
          AND o.expiresAt < :now
        """)
    int expirePendingOrders(@Param("now") Instant now);

    // Used by the expiry scheduler to find expired orders so it can
    // release their inventory reservations in the inventory-service.
    @Query("""
        SELECT o FROM Order o
        WHERE o.status = 'PENDING'
          AND o.expiresAt < :now
        """)
    List<Order> findExpiredPendingOrders(@Param("now") Instant now);
}
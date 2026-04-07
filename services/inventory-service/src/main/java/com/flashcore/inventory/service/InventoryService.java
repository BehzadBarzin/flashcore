package com.flashcore.inventory.service;

import com.flashcore.inventory.domain.Inventory;
import com.flashcore.inventory.dto.*;
import com.flashcore.inventory.exception.InsufficientStockException;
import com.flashcore.inventory.exception.InventoryNotFoundException;
import com.flashcore.inventory.mapper.InventoryMapper;
import com.flashcore.inventory.repository.InventoryRepository;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.concurrent.TimeUnit;

@Slf4j
@Service
@Transactional(readOnly = true)
public class InventoryService {

    private final InventoryRepository inventoryRepository;
    private final InventoryMapper inventoryMapper;
    private final RedissonClient redissonClient;
    private final SimpMessagingTemplate messagingTemplate;

    @Value("${app.inventory.lock-lease-seconds:5}")
    private long lockLeaseSeconds;

    @Value("${app.inventory.lock-wait-seconds:2}")
    private long lockWaitSeconds;

    private final Counter reservationSuccessCounter;
    private final Counter reservationFailedCounter;
    private final Counter oversellPreventedCounter;

    public InventoryService(InventoryRepository inventoryRepository,
                            InventoryMapper inventoryMapper,
                            RedissonClient redissonClient,
                            SimpMessagingTemplate messagingTemplate,
                            MeterRegistry meterRegistry) {
        this.inventoryRepository = inventoryRepository;
        this.inventoryMapper      = inventoryMapper;
        this.redissonClient       = redissonClient;
        this.messagingTemplate    = messagingTemplate;

        this.reservationSuccessCounter = Counter.builder("inventory.reservation.success")
                .description("Successful stock reservations")
                .register(meterRegistry);
        this.reservationFailedCounter = Counter.builder("inventory.reservation.failed")
                .description("Failed stock reservations (insufficient stock)")
                .register(meterRegistry);
        this.oversellPreventedCounter = Counter.builder("inventory.oversell.prevented")
                .description("Oversell attempts prevented by locking")
                .register(meterRegistry);
    }

    // ─── READ ─────────────────────────────────────────────────────────────────

    public InventoryDto getInventory(Long productId) {
        return inventoryRepository.findByProductId(productId)
                .map(inventoryMapper::toDto)
                .orElseThrow(() -> new InventoryNotFoundException(productId));
    }

    // ─── WRITE ────────────────────────────────────────────────────────────────

    // reserveStock is the most critical method in the entire FlashCore system.
    // It must guarantee: if it returns successfully, stock was atomically
    // decremented; if it throws, stock is unchanged.
    //
    // The two-layer locking strategy:
    //   Layer 1 (Redis): prevents more than one thread at a time from
    //                    reaching the database for the same product.
    //   Layer 2 (DB):    SELECT FOR UPDATE ensures the read-check-write
    //                    cycle inside one transaction is atomic at the DB level.
    //
    // Why @Transactional here specifically?
    // The @Transactional boundary must SPAN the findByProductIdForUpdate() call
    // AND the save() call. If the transaction closes between these two calls,
    // the FOR UPDATE lock is released before we write — making it useless.
    // @Transactional(readOnly = true) at the class level would give us a
    // read-only transaction that CANNOT write. We override it here.
    @Transactional
    public InventoryDto reserveStock(ReserveStockRequest request) {
        Long productId = request.productId();
        int  quantity  = request.quantity();

        // Redis lock key is per-product. Lock contention is isolated:
        // reserving product #1 does not block reserving product #2.
        RLock lock = redissonClient.getLock("lock:inventory:" + productId);

        try {
            // tryLock: attempt to acquire within lockWaitSeconds.
            // If the lock is not available (another thread is processing
            // this product), wait up to lockWaitSeconds, then give up.
            boolean acquired = lock.tryLock(lockWaitSeconds, lockLeaseSeconds, TimeUnit.SECONDS);

            if (!acquired) {
                // Lock timeout means the system is under extreme load for this product.
                // We treat this as out-of-stock for the caller — fail fast rather
                // than queuing the request. A queued request would eventually succeed
                // or fail, but the user's browser has already moved on.
                log.warn("Could not acquire inventory lock for product {} — " +
                        "treating as temporarily unavailable", productId);
                oversellPreventedCounter.increment();
                throw new InsufficientStockException(productId, quantity, 0);
            }

            try {
                // findByProductIdForUpdate issues SELECT ... FOR UPDATE.
                // This acquires an exclusive DB row lock inside the current transaction.
                // Even if two threads somehow passed the Redis lock simultaneously
                // (e.g. during Redis failover), only one can hold the DB lock.
                Inventory inventory = inventoryRepository
                        .findByProductIdForUpdate(productId)
                        .orElseThrow(() -> new InventoryNotFoundException(productId));

                // Check inside the lock, with the freshest DB data.
                // Never check stock from a value read before the lock was acquired —
                // that value is stale and will cause oversell.
                if (inventory.getAvailableStock() < quantity) {
                    reservationFailedCounter.increment();
                    throw new InsufficientStockException(
                            productId, quantity, inventory.getAvailableStock());
                }

                // Perform the state transition on the entity.
                // Inventory.reserve() enforces the invariant internally;
                // it will throw IllegalStateException if the math doesn't add up,
                // which is a programmer error (should never happen given the check above).
                inventory.reserve(quantity);
                Inventory saved = inventoryRepository.save(inventory);

                reservationSuccessCounter.increment();
                log.info("Stock reserved: productId={}, quantity={}, remaining={}",
                        productId, quantity, saved.getAvailableStock());

                // Broadcast the new inventory count to all WebSocket subscribers.
                // This runs AFTER the save() but INSIDE the transaction.
                // If the transaction later rolls back, we will have broadcast
                // a stock count that reverts. This is an acceptable trade-off:
                // a momentary display of incorrect stock is less harmful than
                // adding commit-notification complexity.
                //
                // For stricter correctness: move the broadcast to a
                // @TransactionalEventListener(phase = AFTER_COMMIT) so it
                // only fires after the DB commit is confirmed.
                broadcastInventoryUpdate(saved);

                return inventoryMapper.toDto(saved);

            } finally {
                lock.unlock();
            }

        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.error("Interrupted while acquiring inventory lock for product {}", productId, e);
            throw new InsufficientStockException(productId, quantity, 0);
        }
    }

    @Transactional
    public InventoryDto releaseStock(Long productId, int quantity) {
        RLock lock = redissonClient.getLock("lock:inventory:" + productId);
        try {
            boolean acquired = lock.tryLock(lockWaitSeconds, lockLeaseSeconds, TimeUnit.SECONDS);
            if (!acquired) {
                log.error("Could not acquire lock to release stock for product {}", productId);
                throw new RuntimeException("Could not release stock — lock unavailable");
            }
            try {
                Inventory inventory = inventoryRepository
                        .findByProductIdForUpdate(productId)
                        .orElseThrow(() -> new InventoryNotFoundException(productId));

                inventory.release(quantity);
                Inventory saved = inventoryRepository.save(inventory);

                log.info("Stock released: productId={}, quantity={}, available={}",
                        productId, quantity, saved.getAvailableStock());
                broadcastInventoryUpdate(saved);
                return inventoryMapper.toDto(saved);

            } finally {
                lock.unlock();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException("Interrupted during stock release", e);
        }
    }

    @Transactional
    public InventoryDto confirmStock(Long productId, int quantity) {
        RLock lock = redissonClient.getLock("lock:inventory:" + productId);
        try {
            boolean acquired = lock.tryLock(lockWaitSeconds, lockLeaseSeconds, TimeUnit.SECONDS);
            if (!acquired) {
                throw new RuntimeException("Could not confirm stock — lock unavailable");
            }
            try {
                Inventory inventory = inventoryRepository
                        .findByProductIdForUpdate(productId)
                        .orElseThrow(() -> new InventoryNotFoundException(productId));

                inventory.confirm(quantity);
                Inventory saved = inventoryRepository.save(inventory);

                log.info("Stock confirmed sold: productId={}, quantity={}", productId, quantity);
                broadcastInventoryUpdate(saved);
                return inventoryMapper.toDto(saved);

            } finally {
                lock.unlock();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException("Interrupted during stock confirmation", e);
        }
    }

    @Transactional
    @PreAuthorize("hasRole('ADMIN')")
    public InventoryDto addStock(Long productId, StockUpdateRequest request) {
        RLock lock = redissonClient.getLock("lock:inventory:" + productId);
        try {
            boolean acquired = lock.tryLock(lockWaitSeconds, lockLeaseSeconds, TimeUnit.SECONDS);
            if (!acquired) {
                throw new RuntimeException("Could not add stock — lock unavailable");
            }
            try {
                Inventory inventory = inventoryRepository
                        .findByProductIdForUpdate(productId)
                        .orElseThrow(() -> new InventoryNotFoundException(productId));

                inventory.addStock(request.quantity());
                Inventory saved = inventoryRepository.save(inventory);

                log.info("Stock added: productId={}, added={}, new total={}",
                        productId, request.quantity(), saved.getTotalStock());
                broadcastInventoryUpdate(saved);
                return inventoryMapper.toDto(saved);

            } finally {
                lock.unlock();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException("Interrupted during stock addition", e);
        }
    }

    @Transactional
    @PreAuthorize("hasRole('ADMIN')")
    public InventoryDto createInventory(Long productId, int initialStock) {
        if (inventoryRepository.existsByProductId(productId)) {
            throw new IllegalArgumentException(
                    "Inventory record already exists for product: " + productId);
        }

        Inventory inventory = Inventory.builder()
                .productId(productId)
                .availableStock(initialStock)
                .reservedStock(0)
                .totalStock(initialStock)
                .version(0L)
                .build();

        Inventory saved = inventoryRepository.save(inventory);
        log.info("Inventory created: productId={}, initialStock={}", productId, initialStock);
        broadcastInventoryUpdate(saved);
        return inventoryMapper.toDto(saved);
    }

    // ─── WEBSOCKET BROADCAST ──────────────────────────────────────────────────

    // SimpMessagingTemplate.convertAndSend() serializes the payload to JSON
    // and sends a STOMP MESSAGE frame to every client subscribed to the destination.
    // The Spring in-memory broker routes the message to all active subscriptions.
    //
    // The destination pattern /topic/inventory/{productId} allows clients to
    // subscribe to a SPECIFIC product's inventory rather than all products.
    // This is important: the analytics dashboard might subscribe to all products
    // (/topic/inventory/**) but a product detail page only subscribes to one.
    // Fine-grained topics reduce unnecessary message delivery.
    private void broadcastInventoryUpdate(Inventory inventory) {
        String destination = "/topic/inventory/" + inventory.getProductId();
        InventoryBroadcastMessage message =
                InventoryBroadcastMessage.from(inventory.getProductId(),
                        inventory.getAvailableStock());

        messagingTemplate.convertAndSend(destination, message);

        log.debug("Broadcast inventory update to {}: availableStock={}",
                destination, inventory.getAvailableStock());
    }
}
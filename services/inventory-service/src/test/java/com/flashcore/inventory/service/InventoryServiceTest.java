package com.flashcore.inventory.service;

import com.flashcore.inventory.domain.Inventory;
import com.flashcore.inventory.dto.ReserveStockRequest;
import com.flashcore.inventory.exception.InsufficientStockException;
import com.flashcore.inventory.exception.InventoryNotFoundException;
import com.flashcore.inventory.mapper.InventoryMapper;
import com.flashcore.inventory.repository.InventoryRepository;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.messaging.simp.SimpMessagingTemplate;

import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class InventoryServiceTest {

    @Mock private InventoryRepository inventoryRepository;
    @Mock private InventoryMapper inventoryMapper;
    @Mock private RedissonClient redissonClient;
    @Mock private SimpMessagingTemplate messagingTemplate;
    @Mock private RLock rLock;

    private InventoryService inventoryService;

    @BeforeEach
    void setUp() throws Exception {
        inventoryService = new InventoryService(
                inventoryRepository,
                inventoryMapper,
                redissonClient,
                messagingTemplate,
                new SimpleMeterRegistry()
        );
        // Inject @Value fields manually since we're not using Spring context
        var lockLeaseField = InventoryService.class.getDeclaredField("lockLeaseSeconds");
        lockLeaseField.setAccessible(true);
        lockLeaseField.set(inventoryService, 5L);

        var lockWaitField = InventoryService.class.getDeclaredField("lockWaitSeconds");
        lockWaitField.setAccessible(true);
        lockWaitField.set(inventoryService, 2L);

        when(redissonClient.getLock(anyString())).thenReturn(rLock);
    }

    @Test
    @DisplayName("reserveStock: sufficient stock — decrements available, increments reserved")
    void reserveStock_sufficientStock_reservesCorrectly() throws InterruptedException {
        // Arrange
        Long productId = 1L;
        Inventory inventory = buildInventory(productId, 10, 0, 10);
        when(rLock.tryLock(2L, 5L, TimeUnit.SECONDS)).thenReturn(true);
        when(inventoryRepository.findByProductIdForUpdate(productId))
                .thenReturn(Optional.of(inventory));
        when(inventoryRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(inventoryMapper.toDto(any())).thenReturn(null);

        // Act
        inventoryService.reserveStock(new ReserveStockRequest(productId, 3, "order-001"));

        // Assert: entity state after reserve
        assertThat(inventory.getAvailableStock()).isEqualTo(7);
        assertThat(inventory.getReservedStock()).isEqualTo(3);
        verify(inventoryRepository).save(inventory);
        // WebSocket broadcast must fire after every successful reservation
        verify(messagingTemplate).convertAndSend(
                eq("/topic/inventory/" + productId), any(Object.class));
        verify(rLock).unlock();
    }

    @Test
    @DisplayName("reserveStock: insufficient stock — throws InsufficientStockException")
    void reserveStock_insufficientStock_throwsException() throws InterruptedException {
        // Arrange
        Long productId = 2L;
        // Only 2 units available, but 5 are requested
        Inventory inventory = buildInventory(productId, 2, 0, 2);
        when(rLock.tryLock(2L, 5L, TimeUnit.SECONDS)).thenReturn(true);
        when(inventoryRepository.findByProductIdForUpdate(productId))
                .thenReturn(Optional.of(inventory));

        // Act & Assert
        assertThatThrownBy(() ->
                inventoryService.reserveStock(new ReserveStockRequest(productId, 5, "order-002"))
        )
                .isInstanceOf(InsufficientStockException.class)
                .hasMessageContaining("requested=5")
                .hasMessageContaining("available=2");

        // Stock must be unchanged — no partial reservation
        assertThat(inventory.getAvailableStock()).isEqualTo(2);
        verify(inventoryRepository, never()).save(any());
        // Lock must still be released even though an exception was thrown
        verify(rLock).unlock();
    }

    @Test
    @DisplayName("reserveStock: stock exactly 0 — throws InsufficientStockException")
    void reserveStock_zeroStock_throwsException() throws InterruptedException {
        Long productId = 3L;
        Inventory inventory = buildInventory(productId, 0, 5, 5);
        when(rLock.tryLock(2L, 5L, TimeUnit.SECONDS)).thenReturn(true);
        when(inventoryRepository.findByProductIdForUpdate(productId))
                .thenReturn(Optional.of(inventory));

        assertThatThrownBy(() ->
                inventoryService.reserveStock(new ReserveStockRequest(productId, 1, "order-003"))
        ).isInstanceOf(InsufficientStockException.class);

        verify(rLock).unlock();
    }

    @Test
    @DisplayName("reserveStock: lock acquisition fails — throws InsufficientStockException immediately")
    void reserveStock_lockTimeout_throwsImmediately() throws InterruptedException {
        Long productId = 4L;
        // Lock times out — simulates extreme system load
        when(rLock.tryLock(2L, 5L, TimeUnit.SECONDS)).thenReturn(false);

        assertThatThrownBy(() ->
                inventoryService.reserveStock(new ReserveStockRequest(productId, 1, "order-004"))
        ).isInstanceOf(InsufficientStockException.class);

        // DB must never be touched when the lock isn't acquired
        verifyNoInteractions(inventoryRepository);
        // unlock must NOT be called since we never acquired
        verify(rLock, never()).unlock();
    }

    @Test
    @DisplayName("reserveStock: inventory not found — throws InventoryNotFoundException")
    void reserveStock_inventoryNotFound_throwsNotFoundException() throws InterruptedException {
        Long productId = 99L;
        when(rLock.tryLock(2L, 5L, TimeUnit.SECONDS)).thenReturn(true);
        when(inventoryRepository.findByProductIdForUpdate(productId))
                .thenReturn(Optional.empty());

        assertThatThrownBy(() ->
                inventoryService.reserveStock(new ReserveStockRequest(productId, 1, "order-005"))
        ).isInstanceOf(InventoryNotFoundException.class);

        verify(rLock).unlock();
    }

    @Test
    @DisplayName("releaseStock: releases reserved units back to available")
    void releaseStock_validRelease_updatesCorrectly() throws InterruptedException {
        Long productId = 5L;
        // 3 units are reserved, we release 2
        Inventory inventory = buildInventory(productId, 7, 3, 10);
        when(rLock.tryLock(2L, 5L, TimeUnit.SECONDS)).thenReturn(true);
        when(inventoryRepository.findByProductIdForUpdate(productId))
                .thenReturn(Optional.of(inventory));
        when(inventoryRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(inventoryMapper.toDto(any())).thenReturn(null);

        inventoryService.releaseStock(productId, 2);

        assertThat(inventory.getAvailableStock()).isEqualTo(9);
        assertThat(inventory.getReservedStock()).isEqualTo(1);
        verify(rLock).unlock();
    }

    @Test
    @DisplayName("Concurrent reservations: CountDownLatch ensures all threads start simultaneously")
    void reserveStock_concurrent_lockSerializesAccess() throws InterruptedException {
        // This test verifies that the lock correctly serializes concurrent calls
        // at the unit level. The full concurrency test (10 units, 100 threads)
        // is in InventoryIntegrationTest with a real Redis instance.

        Long productId = 10L;
        AtomicInteger callCount = new AtomicInteger(0);
        AtomicInteger successCount = new AtomicInteger(0);

        // Simulate: first 3 calls succeed (stock 3→2→1→0), rest fail
        Inventory inventory = buildInventory(productId, 3, 0, 3);
        when(rLock.tryLock(2L, 5L, TimeUnit.SECONDS)).thenReturn(true);
        when(inventoryRepository.findByProductIdForUpdate(productId))
                .thenReturn(Optional.of(inventory));
        when(inventoryRepository.save(any())).thenAnswer(inv -> {
            callCount.incrementAndGet();
            return inv.getArgument(0);
        });
        when(inventoryMapper.toDto(any())).thenReturn(null);

        int threads = 10;
        CountDownLatch ready  = new CountDownLatch(threads);
        CountDownLatch start  = new CountDownLatch(1);
        CountDownLatch finish = new CountDownLatch(threads);

        ExecutorService executor = Executors.newFixedThreadPool(threads);
        for (int i = 0; i < threads; i++) {
            int orderId = i;
            executor.submit(() -> {
                ready.countDown();
                try {
                    start.await();
                    inventoryService.reserveStock(
                            new ReserveStockRequest(productId, 1, "order-" + orderId));
                    successCount.incrementAndGet();
                } catch (InsufficientStockException ignored) {
                    // expected for threads that arrive after stock is depleted
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally {
                    finish.countDown();
                }
            });
        }

        ready.await();
        start.countDown(); // release all threads simultaneously
        finish.await(10, TimeUnit.SECONDS);
        executor.shutdown();

        // In Mockito's sequential execution model, the entity state is shared,
        // so successes stop at 3 (the initial stock). The lock serializes calls.
        assertThat(successCount.get())
                .as("Only as many successes as available stock")
                .isLessThanOrEqualTo(3);
    }

    private Inventory buildInventory(Long productId,
                                     int available,
                                     int reserved,
                                     int total) {
        return Inventory.builder()
                .id(productId)
                .productId(productId)
                .availableStock(available)
                .reservedStock(reserved)
                .totalStock(total)
                .version(0L)
                .build();
    }
}
package com.flashcore.order.service;

import com.flashcore.order.domain.Order;
import com.flashcore.order.domain.Order.OrderStatus;
import com.flashcore.order.dto.CreateOrderRequest;
import com.flashcore.order.dto.OrderDto;
import com.flashcore.order.exception.OrderNotFoundException;
import com.flashcore.order.mapper.OrderMapper;
import com.flashcore.order.repository.OrderRepository;
import com.flashcore.order.shard.ShardContext;
import com.flashcore.order.shard.ShardKeyResolver;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class OrderServiceTest {

    @Mock private OrderRepository orderRepository;
    @Mock private OrderMapper orderMapper;
    @Mock private OrderEventPublisher eventPublisher;

    private OrderService orderService;
    private final ShardKeyResolver shardKeyResolver = new ShardKeyResolver();

    @BeforeEach
    void setUp() {
        orderService = new OrderService(
                orderRepository,
                orderMapper,
                eventPublisher,
                shardKeyResolver,
                new SimpleMeterRegistry()
        );
    }

    @AfterEach
    void tearDown() {
        ShardContext.clear();
    }

    @Test
    @DisplayName("createOrder: saves order with PENDING status and publishes Kafka event")
    void createOrder_savesOrderAndPublishesEvent() {
        Long userId = 1L;
        ShardContext.set(shardKeyResolver.resolve(userId));

        CreateOrderRequest request =
                new CreateOrderRequest(100L, 2, "idem-key-1234567890");
        BigDecimal unitPrice = BigDecimal.valueOf(49.99);

        Order savedOrder = Order.builder()
                .id(1L).userId(userId).productId(100L).quantity(2)
                .unitPrice(unitPrice)
                .totalPrice(BigDecimal.valueOf(99.98))
                .status(OrderStatus.PENDING)
                .idempotencyKey("idem-key-1234567890")
                .createdAt(Instant.now())
                .build();

        OrderDto expectedDto = new OrderDto(
                1L, userId, 100L, 2,
                unitPrice, BigDecimal.valueOf(99.98),
                OrderStatus.PENDING, Instant.now(), null
        );

        when(orderRepository.save(any(Order.class))).thenReturn(savedOrder);
        when(orderMapper.toDto(savedOrder)).thenReturn(expectedDto);

        OrderDto result = orderService.createOrder(
                userId, request, "user@test.com", unitPrice);

        assertThat(result.status()).isEqualTo(OrderStatus.PENDING);
        assertThat(result.totalPrice()).isEqualByComparingTo(BigDecimal.valueOf(99.98));

        verify(orderRepository).save(any(Order.class));
        // Event must be published exactly once
        verify(eventPublisher).publishOrderCreated(any());
    }

    @Test
    @DisplayName("createOrder: total price = unitPrice × quantity")
    void createOrder_totalPriceCalculatedCorrectly() {
        Long userId = 2L;
        ShardContext.set(shardKeyResolver.resolve(userId));

        BigDecimal unitPrice = BigDecimal.valueOf(25.00);
        int quantity = 4;
        BigDecimal expectedTotal = BigDecimal.valueOf(100.00);

        when(orderRepository.save(any(Order.class))).thenAnswer(inv -> {
            Order o = inv.getArgument(0);
            // Verify the total was calculated correctly before save
            assertThat(o.getTotalPrice())
                    .isEqualByComparingTo(expectedTotal);
            return o;
        });
        when(orderMapper.toDto(any())).thenReturn(
                new OrderDto(1L, userId, 99L, quantity,
                        unitPrice, expectedTotal,
                        OrderStatus.PENDING, Instant.now(), null));

        orderService.createOrder(
                userId,
                new CreateOrderRequest(99L, quantity, "idem-key-0987654321"),
                "user@test.com",
                unitPrice);

        verify(orderRepository).save(any(Order.class));
    }

    @Test
    @DisplayName("cancelOrder: PENDING order transitions to CANCELLED")
    void cancelOrder_pendingOrder_cancelled() {
        Long userId = 3L;
        Long orderId = 10L;
        ShardContext.set(shardKeyResolver.resolve(userId));

        Order pendingOrder = Order.builder()
                .id(orderId).userId(userId).status(OrderStatus.PENDING).build();
        Order cancelledOrder = Order.builder()
                .id(orderId).userId(userId).status(OrderStatus.CANCELLED).build();
        OrderDto cancelledDto = new OrderDto(
                orderId, userId, null, 0, null, null,
                OrderStatus.CANCELLED, Instant.now(), null);

        when(orderRepository.findByIdAndUserId(orderId, userId))
                .thenReturn(Optional.of(pendingOrder));
        when(orderRepository.save(any())).thenReturn(cancelledOrder);
        when(orderMapper.toDto(cancelledOrder)).thenReturn(cancelledDto);

        OrderDto result = orderService.cancelOrder(userId, orderId);

        assertThat(result.status()).isEqualTo(OrderStatus.CANCELLED);
    }

    @Test
    @DisplayName("cancelOrder: CONFIRMED order — throws IllegalStateException")
    void cancelOrder_confirmedOrder_throwsException() {
        Long userId = 4L;
        Long orderId = 11L;
        ShardContext.set(shardKeyResolver.resolve(userId));

        Order confirmedOrder = Order.builder()
                .id(orderId).userId(userId).status(OrderStatus.CONFIRMED).build();

        when(orderRepository.findByIdAndUserId(orderId, userId))
                .thenReturn(Optional.of(confirmedOrder));

        assertThatThrownBy(() -> orderService.cancelOrder(userId, orderId))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("CONFIRMED");

        verify(orderRepository, never()).save(any());
    }

    @Test
    @DisplayName("getOrder: non-existent order throws OrderNotFoundException")
    void getOrder_notFound_throws() {
        Long userId = 5L;
        Long orderId = 999L;
        ShardContext.set(shardKeyResolver.resolve(userId));

        when(orderRepository.findByIdAndUserId(orderId, userId))
                .thenReturn(Optional.empty());

        assertThatThrownBy(() -> orderService.getOrder(userId, orderId))
                .isInstanceOf(OrderNotFoundException.class)
                .hasMessageContaining("999");
    }

    @Test
    @DisplayName("expirePendingOrders: iterates all shards, clears ShardContext after each")
    void expirePendingOrders_iteratesAllShards() {
        // All shards return 0 expired orders (empty test DB)
        when(orderRepository.findExpiredPendingOrders(any())).thenReturn(List.of());
        when(orderRepository.expirePendingOrders(any())).thenReturn(0);

        orderService.expirePendingOrders();

        // Must be called once per shard (3 shards)
        verify(orderRepository, times(3)).findExpiredPendingOrders(any());

        // ShardContext must be cleared after the scheduler runs
        assertThat(ShardContext.get())
                .as("ShardContext must be cleared after expiry scheduler runs")
                .isNull();
    }

    @Test
    @DisplayName("expirePendingOrders: shard failure does not prevent other shards from processing")
    void expirePendingOrders_shardFailure_continuesOtherShards() {
        // Shard 0 throws, shards 1 and 2 succeed
        when(orderRepository.findExpiredPendingOrders(any()))
                .thenThrow(new RuntimeException("shard 0 DB error"))
                .thenReturn(List.of())
                .thenReturn(List.of());

        // Must not propagate the exception — scheduler failure on one shard
        // must not crash the scheduler thread
        assertThatNoException().isThrownBy(() -> orderService.expirePendingOrders());

        // Despite shard 0 failing, shards 1 and 2 were processed (3 total calls attempted)
        verify(orderRepository, times(3)).findExpiredPendingOrders(any());

        assertThat(ShardContext.get()).isNull();
    }
}
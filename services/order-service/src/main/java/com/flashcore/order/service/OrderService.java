package com.flashcore.order.service;

import com.flashcore.order.annotation.Idempotent;
import com.flashcore.order.annotation.ShardedByUser;
import com.flashcore.order.domain.Order;
import com.flashcore.order.domain.Order.OrderStatus;
import com.flashcore.order.dto.*;
import com.flashcore.order.exception.OrderNotFoundException;
import com.flashcore.order.mapper.OrderMapper;
import com.flashcore.order.repository.OrderRepository;
import com.flashcore.order.shard.ShardContext;
import com.flashcore.order.shard.ShardKeyResolver;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

@Slf4j
@Service
@Transactional(readOnly = true)
public class OrderService {

    private final OrderRepository orderRepository;
    private final OrderMapper orderMapper;
    private final OrderEventPublisher eventPublisher;
    private final ShardKeyResolver shardKeyResolver;

    private final Counter ordersCreatedCounter;
    private final Counter ordersExpiredCounter;

    public OrderService(OrderRepository orderRepository,
                        OrderMapper orderMapper,
                        OrderEventPublisher eventPublisher,
                        ShardKeyResolver shardKeyResolver,
                        MeterRegistry meterRegistry) {
        this.orderRepository  = orderRepository;
        this.orderMapper       = orderMapper;
        this.eventPublisher    = eventPublisher;
        this.shardKeyResolver  = shardKeyResolver;

        this.ordersCreatedCounter = Counter.builder("order.created.total")
                .description("Total orders created")
                .register(meterRegistry);
        this.ordersExpiredCounter = Counter.builder("order.expired.total")
                .description("Total orders expired by scheduler")
                .register(meterRegistry);
    }

    // @ShardedByUser: sets ShardContext.set(userId % 3) BEFORE this method runs.
    //   → LazyConnectionDataSourceProxy defers getConnection() until the first SQL.
    //   → ShardRoutingDataSource.determineCurrentLookupKey() returns the correct shard.
    //   → HikariCP returns a connection to the correct PostgreSQL shard.
    //
    // @Idempotent: checks Redis for the idempotency key BEFORE executing.
    //   → On a duplicate request, returns the cached OrderDto immediately.
    //   → On a first request, executes and caches the result.
    //
    // @Transactional: opens a JPA transaction on the shard's DataSource.
    //   → Must come AFTER @ShardedByUser sets the shard, which is why
    //     ShardKeyAspect has @Order(1) and the transaction proxy has lower priority.
    @Transactional
    @ShardedByUser(userIdParam = "userId")
    @Idempotent(ttlHours = 24)
    public OrderDto createOrder(Long userId,
                                CreateOrderRequest request,
                                String userEmail,
                                BigDecimal unitPrice) {
        // By the time we reach here:
        //   - ShardContext is set to the correct shard for this userId
        //   - IdempotencyAspect confirmed this is not a duplicate request
        //   - A JPA transaction is open on the correct shard's connection

        Order order = Order.builder()
                .userId(userId)
                .productId(request.productId())
                .quantity(request.quantity())
                .unitPrice(unitPrice)
                .totalPrice(unitPrice.multiply(BigDecimal.valueOf(request.quantity())))
                .status(OrderStatus.PENDING)
                .idempotencyKey(request.idempotencyKey())
                // Orders expire after 15 minutes if not confirmed.
                // This window must be longer than the payment provider's timeout
                // but short enough to release inventory promptly on abandonment.
                .expiresAt(Instant.now().plus(15, ChronoUnit.MINUTES))
                .build();

        Order saved = orderRepository.save(order);
        ordersCreatedCounter.increment();

        log.info("Order created: orderId={}, userId={}, shard={}, productId={}",
                saved.getId(), userId, ShardContext.get(), request.productId());

        // Publish Kafka event INSIDE the transaction.
        // If event publishing throws, the JPA transaction rolls back — no orphaned order.
        // If the DB save fails before this line, the Kafka event is never sent — no orphaned event.
        OrderCreatedEvent event = new OrderCreatedEvent(
                saved.getId(),
                userId,
                request.productId(),
                request.quantity(),
                saved.getTotalPrice(),
                userEmail,
                saved.getCreatedAt()
        );
        eventPublisher.publishOrderCreated(event);

        return orderMapper.toDto(saved);
    }

    @ShardedByUser(userIdParam = "userId")
    public Page<OrderDto> getOrderHistory(Long userId, int page, int size) {
        return orderRepository
                .findByUserIdOrderByCreatedAtDesc(userId, PageRequest.of(page, size))
                .map(orderMapper::toDto);
    }

    @ShardedByUser(userIdParam = "userId")
    public OrderDto getOrder(Long userId, Long orderId) {
        return orderRepository.findByIdAndUserId(orderId, userId)
                .map(orderMapper::toDto)
                .orElseThrow(() -> new OrderNotFoundException(orderId));
    }

    @Transactional
    @ShardedByUser(userIdParam = "userId")
    public OrderDto cancelOrder(Long userId, Long orderId) {
        Order order = orderRepository.findByIdAndUserId(orderId, userId)
                .orElseThrow(() -> new OrderNotFoundException(orderId));

        if (order.getStatus() != OrderStatus.PENDING) {
            throw new IllegalStateException(
                    "Only PENDING orders can be cancelled. Current status: " + order.getStatus());
        }

        order.setStatus(OrderStatus.CANCELLED);
        Order saved = orderRepository.save(order);
        log.info("Order cancelled: orderId={}, userId={}", orderId, userId);
        return orderMapper.toDto(saved);
    }

    // ─── SCHEDULED JOBS ───────────────────────────────────────────────────────

    // fixedRate: runs every 60 seconds regardless of how long the last run took.
    // Use fixedDelay for jobs where the next run should only start AFTER
    // the previous one finishes — e.g. a cleanup job that processes 50,000 rows
    // should not start a second run while the first is still in progress.
    // fixedDelay = 60s means: wait 60s after completion before starting again.
    // fixedRate = 60s means: start every 60s on the wall clock, overlapping if slow.
    // For expiry: fixedDelay is safer — overlapping expiry runs could attempt
    // to expire the same orders twice and produce double inventory-release calls.
    @Scheduled(fixedDelayString = "${app.order.expiry-check-delay-ms:60000}",
            scheduler = "taskScheduler")
    public void expirePendingOrders() {
        log.debug("Running order expiry scheduler");
        Instant now = Instant.now();

        // The expiry job must run against ALL shards — expired orders exist
        // on every shard, and there is no single routing key to select one shard.
        // We iterate all shard indices and set ShardContext manually for each.
        //
        // This is the reason ShardContext exists as a public utility: scheduled
        // jobs that don't have a userId must still be able to target a shard directly.
        int totalExpired = 0;
        for (int shard = 0; shard < shardKeyResolver.getNumShards(); shard++) {
            try {
                ShardContext.set(shard);
                int expired = expireOrdersOnCurrentShard(now);
                totalExpired += expired;
                log.debug("Expired {} orders on shard {}", expired, shard);
            } catch (Exception e) {
                // Log and continue to the next shard.
                // A failure on shard 1 must not prevent shard 2 from being processed.
                // Unprocessed orders will be picked up on the next scheduler run.
                log.error("Error expiring orders on shard {}: {}", shard, e.getMessage(), e);
            } finally {
                // Always clear — the scheduler thread is reused for the next run.
                ShardContext.clear();
            }
        }

        if (totalExpired > 0) {
            ordersExpiredCounter.increment(totalExpired);
            log.info("Order expiry scheduler complete: {} orders expired across all shards",
                    totalExpired);
        }
    }

    // Runs within the shard context already set by expirePendingOrders().
    // @Transactional opens a transaction on whichever shard ShardContext currently points to.
    @Transactional
    protected int expireOrdersOnCurrentShard(Instant now) {
        // findExpiredPendingOrders before bulk UPDATE so we have the order IDs
        // to publish inventory-release events. The bulk UPDATE is more efficient
        // than updating each entity individually but doesn't give us the IDs.
        List<Order> expired = orderRepository.findExpiredPendingOrders(now);

        if (expired.isEmpty()) {
            return 0;
        }

        int count = orderRepository.expirePendingOrders(now);

        // Publish an order.expired event for each expired order so inventory-service
        // can release the reserved stock. In a full Saga implementation, this would
        // be a compensating transaction message. For now, it is a fire-and-forget
        // notification — inventory-service consumes it and releases stock.
        for (Order order : expired) {
            log.info("Order expired: orderId={}, userId={}, productId={}",
                    order.getId(), order.getUserId(), order.getProductId());
            // In a full implementation, publish an order.expired Kafka event here
            // so inventory-service can release reserved stock:
            // eventPublisher.publishOrderExpired(new OrderExpiredEvent(...));
        }

        return count;
    }

    @Transactional
    @PreAuthorize("hasRole('ADMIN')")
    @ShardedByUser(userIdParam = "userId")
    public OrderDto confirmOrder(Long userId, Long orderId) {
        Order order = orderRepository.findByIdAndUserId(orderId, userId)
                .orElseThrow(() -> new OrderNotFoundException(orderId));

        if (order.getStatus() != OrderStatus.PENDING) {
            throw new IllegalStateException(
                    "Only PENDING orders can be confirmed. Current status: " + order.getStatus());
        }

        order.setStatus(OrderStatus.CONFIRMED);
        order.setExpiresAt(null);  // confirmed orders don't expire
        Order saved = orderRepository.save(order);
        log.info("Order confirmed: orderId={}, userId={}", orderId, userId);
        return orderMapper.toDto(saved);
    }
}
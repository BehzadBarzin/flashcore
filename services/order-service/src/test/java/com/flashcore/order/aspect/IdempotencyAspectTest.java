package com.flashcore.order.aspect;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.flashcore.order.annotation.Idempotent;
import com.flashcore.order.dto.OrderDto;
import com.flashcore.order.domain.Order.OrderStatus;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.redisson.api.RBucket;
import org.redisson.api.RedissonClient;
import org.springframework.aop.aspectj.annotation.AspectJProxyFactory;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class IdempotencyAspectTest {

    @Mock private RedissonClient redissonClient;
    @Mock private RBucket<String> rBucket;

    private IdempotencyAspect aspect;
    private TestIdempotentService proxiedService;
    private final ObjectMapper objectMapper = new ObjectMapper()
            .registerModule(new com.fasterxml.jackson.datatype.jsr310.JavaTimeModule());

    @BeforeEach
    void setUp() {
        aspect = new IdempotencyAspect(redissonClient, objectMapper);

        AspectJProxyFactory factory = new AspectJProxyFactory(new TestIdempotentService());
        factory.addAspect(aspect);
        proxiedService = factory.getProxy();

        doReturn(rBucket).when(redissonClient).getBucket(anyString());

        // Set up a fake HTTP request with an idempotency key header
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Idempotency-Key", "test-key-12345678");
        RequestContextHolder.setRequestAttributes(
                new ServletRequestAttributes(request));
    }

    @AfterEach
    void tearDown() {
        RequestContextHolder.resetRequestAttributes();
    }

    @Test
    @DisplayName("First request: cache miss → method executes → result cached")
    void firstRequest_cacheMiss_executesAndCaches() throws Exception {
        when(rBucket.get()).thenReturn(null); // cache miss

        OrderDto result = proxiedService.createTestOrder("user@test.com");

        assertThat(result).isNotNull();
        assertThat(result.status()).isEqualTo(OrderStatus.PENDING);

        // Verify the result was stored in Redis
        verify(rBucket).set(anyString(), eq(24L), eq(TimeUnit.HOURS));
    }

    @Test
    @DisplayName("Duplicate request: cache hit → method NOT executed → cached result returned")
    void duplicateRequest_cacheHit_returnsCache_withoutExecutingMethod() throws Exception {
        OrderDto cachedOrder = new OrderDto(
                42L, 1L, 100L, 1,
                BigDecimal.valueOf(99.99),
                BigDecimal.valueOf(99.99),
                OrderStatus.PENDING,
                Instant.now(), null
        );
        // Return the JSON-serialized cached result
        when(rBucket.get()).thenReturn(objectMapper.writeValueAsString(cachedOrder));

        AtomicInteger executionCount = new AtomicInteger(0);
        proxiedService.setExecutionCounter(executionCount);

        OrderDto result = proxiedService.createTestOrder("user@test.com");

        assertThat(result.id()).isEqualTo(42L);
        assertThat(executionCount.get())
                .as("Method body must NOT execute on a duplicate request")
                .isZero();
        // Must NOT store again — the result was already cached
        verify(rBucket, never()).set(anyString(), anyLong(), any());
    }

    @Test
    @DisplayName("No idempotency key header → method executes normally without caching")
    void noIdempotencyKey_proceedsNormally() {
        // Reset to a request without the idempotency key header
        MockHttpServletRequest requestNoKey = new MockHttpServletRequest();
        RequestContextHolder.setRequestAttributes(
                new ServletRequestAttributes(requestNoKey));

        OrderDto result = proxiedService.createTestOrder("user@test.com");

        assertThat(result).isNotNull();
        // Redis must never be touched if there is no key
        verifyNoInteractions(redissonClient);
    }

    @Test
    @DisplayName("Method throws exception → result NOT cached → client can retry")
    void methodThrows_resultNotCached() {
        when(rBucket.get()).thenReturn(null);

        assertThatThrownBy(() -> proxiedService.throwingMethod())
                .isInstanceOf(RuntimeException.class);

        // A failed result must never be cached — that would permanently
        // block the client from retrying with the same idempotency key.
        verify(rBucket, never()).set(anyString(), anyLong(), any());
    }

    // ── Test service ──────────────────────────────────────────────────────────

    static class TestIdempotentService {
        private AtomicInteger counter = new AtomicInteger(0);

        public void setExecutionCounter(AtomicInteger counter) {
            this.counter = counter;
        }

        @Idempotent(ttlHours = 24)
        public OrderDto createTestOrder(String email) {
            counter.incrementAndGet();
            return new OrderDto(
                    1L, 1L, 100L, 1,
                    BigDecimal.valueOf(99.99),
                    BigDecimal.valueOf(99.99),
                    OrderStatus.PENDING,
                    Instant.now(), null
            );
        }

        @Idempotent
        public void throwingMethod() {
            throw new RuntimeException("intentional failure");
        }
    }

    private static org.assertj.core.api.AbstractThrowableAssert<?, ?>
    assertThatThrownBy(ThrowingCallable callable) {
        return org.assertj.core.api.Assertions.assertThatThrownBy(callable::call);
    }

    @FunctionalInterface
    interface ThrowingCallable {
        void call() throws Exception;
    }
}
package com.flashcore.gateway.filter;

import com.flashcore.gateway.properties.RateLimitProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.data.redis.core.ReactiveValueOperations;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class RateLimitingFilterTest {

    @Mock private ReactiveStringRedisTemplate redisTemplate;
    @Mock private ReactiveValueOperations<String, String> valueOps;
    @Mock private GatewayFilterChain filterChain;

    private RateLimitingFilter filter;

    @BeforeEach
    void setUp() {
        RateLimitProperties props = new RateLimitProperties();
        props.setDefaultReplenishRate(10);
        props.setDefaultBurstCapacity(20);
        props.setFlashSaleReplenishRate(50);
        props.setFlashSaleBurstCapacity(100);
        filter = new RateLimitingFilter(redisTemplate, props);

        when(redisTemplate.opsForValue()).thenReturn(valueOps);
        when(filterChain.filter(any())).thenReturn(Mono.empty());
    }

    @Test
    @DisplayName("First request within burst capacity passes through")
    void filter_firstRequest_withinBurstCapacity_passesThrough() {
        when(valueOps.increment(anyString())).thenReturn(Mono.just(1L));
        when(redisTemplate.expire(anyString(), any(Duration.class)))
                .thenReturn(Mono.just(Boolean.TRUE));

        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/api/orders")
                        .header("X-User-Id", "42")
                        .build());

        StepVerifier.create(filter.filter(exchange, filterChain)).verifyComplete();
        verify(filterChain).filter(any());
        assertThat(exchange.getResponse().getStatusCode()).isNotEqualTo(HttpStatus.TOO_MANY_REQUESTS);
    }

    @Test
    @DisplayName("Request exceeding burst capacity returns 429")
    void filter_requestExceedingBurstCapacity_returns429() {
        // Simulate 21st request (burstCapacity = 20)
        when(valueOps.increment(anyString())).thenReturn(Mono.just(21L));

        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/api/orders")
                        .header("X-User-Id", "42")
                        .build());

        StepVerifier.create(filter.filter(exchange, filterChain)).verifyComplete();

        assertThat(exchange.getResponse().getStatusCode())
                .isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        verifyNoInteractions(filterChain);
    }

    @Test
    @DisplayName("Redis failure: fails open and allows request through")
    void filter_redisFailure_failsOpen() {
        when(valueOps.increment(anyString()))
                .thenReturn(Mono.error(new RuntimeException("Redis connection refused")));

        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/api/orders")
                        .header("X-User-Id", "42")
                        .build());

        // Must NOT return 429 — fail open means allow the request
        StepVerifier.create(filter.filter(exchange, filterChain)).verifyComplete();
        verify(filterChain).filter(any()); // Chain was called despite Redis failure
    }

    @Test
    @DisplayName("Request without X-User-Id (public route) skips rate limiting")
    void filter_noUserId_skipsRateLimiting() {
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.post("/auth/login").build());

        StepVerifier.create(filter.filter(exchange, filterChain)).verifyComplete();

        // Redis should not be touched for unauthenticated (public) requests
        verifyNoInteractions(redisTemplate);
        verify(filterChain).filter(any());
    }

    @Test
    @DisplayName("Flash sale endpoint gets higher burst capacity (100)")
    void filter_flashSaleEndpoint_usesHigherLimit() {
        // 51st request — exceeds default burst (20) but within flash sale burst (100)
        when(valueOps.increment(anyString())).thenReturn(Mono.just(51L));
        when(redisTemplate.expire(anyString(), any(Duration.class)))
                .thenReturn(Mono.just(Boolean.TRUE));

        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.post("/api/flash-sales/1/buy")
                        .header("X-User-Id", "42")
                        .build());

        StepVerifier.create(filter.filter(exchange, filterChain)).verifyComplete();

        // Must pass through — 51 < 100 burst capacity for flash-sales routes
        assertThat(exchange.getResponse().getStatusCode())
                .isNotEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        verify(filterChain).filter(any());
    }
}
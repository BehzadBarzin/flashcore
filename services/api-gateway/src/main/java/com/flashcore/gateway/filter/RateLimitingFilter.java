package com.flashcore.gateway.filter;

import com.flashcore.gateway.properties.RateLimitProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;

/**
 * Reactive token bucket rate limiter using Redis.
 *
 * Algorithm: Token Bucket
 * Each user starts with `burstCapacity` tokens in their bucket.
 * Tokens are added at `replenishRate` per second (up to burstCapacity).
 * Each request consumes 1 token.
 * If the bucket is empty, the request is rejected with 429.
 *
 * Why Redis and not an in-memory counter?
 * The gateway may run as multiple instances (horizontal scaling).
 * An in-memory counter only limits requests on ONE instance — a user could
 * send `replenishRate * numInstances` requests per second by distributing
 * across instances. Redis provides a single shared counter across all
 * gateway instances.
 *
 * Why not Spring Cloud Gateway's built-in RequestRateLimiter filter?
 * The built-in filter requires the route to be configured in YAML and uses
 * a KeyResolver bean to identify the requester. Our requirement is more
 * nuanced: we want to rate limit by userId (extracted from the JWT, which
 * JwtAuthenticationFilter just validated). The built-in filter can use
 * the X-User-Id header we inject, but wiring it per-route in YAML is
 * less flexible than a global filter that can apply different limits
 * based on the route path (e.g., flash sale endpoints get higher limits).
 *
 * Redis key format: "rate_limit:{userId}:{windowSecond}"
 * The windowSecond component allows the counter to naturally expire
 * each second without requiring an explicit EXPIRE call on every request.
 *
 * Implementation note: this uses a simplified sliding window counter
 * rather than a full token bucket for clarity. In production, consider
 * the Lua script approach (atomic read-decrement-write) or the
 * Redis WAIT + DECR pattern to prevent race conditions under extreme concurrency.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class RateLimitingFilter implements GlobalFilter, Ordered {

    private final ReactiveStringRedisTemplate redisTemplate;
    private final RateLimitProperties rateLimitProps;

    private static final String RATE_LIMIT_PREFIX = "rl:";
    private static final Duration WINDOW_TTL = Duration.ofSeconds(2);

    @Override
    public int getOrder() {
        return 0; // Runs after JwtAuthenticationFilter (-1) but before routing
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        String userId = exchange.getRequest().getHeaders().getFirst("X-User-Id");

        // If X-User-Id is absent, the request is unauthenticated (public route).
        // Public routes are not rate-limited per-user; skip.
        if (userId == null) {
            return chain.filter(exchange);
        }

        String path = exchange.getRequest().getURI().getPath();
        int replenishRate = getReplenishRate(path);
        int burstCapacity = getBurstCapacity(path);

        // Redis key: one key per user per 1-second window
        // Using Instant.now().getEpochSecond() gives a new key every second —
        // old keys expire via TTL, no manual cleanup needed.
        long currentSecond = Instant.now().getEpochSecond();
        String redisKey = RATE_LIMIT_PREFIX + userId + ":" + currentSecond;

        return redisTemplate.opsForValue()
                .increment(redisKey)              // Atomic increment — returns new value
                .flatMap(requestCount -> {
                    if (requestCount == 1) {
                        // First request in this window — set expiry
                        // (INCR does not reset TTL; we set it once on first use)
                        return redisTemplate.expire(redisKey, WINDOW_TTL)
                                .thenReturn(requestCount);
                    }
                    return Mono.just(requestCount);
                })
                .flatMap(requestCount -> {
                    // Add rate limit headers to the response (informational for clients)
                    exchange.getResponse().getHeaders()
                            .add("X-RateLimit-Limit", String.valueOf(replenishRate));
                    exchange.getResponse().getHeaders()
                            .add("X-RateLimit-Remaining",
                                    String.valueOf(Math.max(0, replenishRate - requestCount)));

                    if (requestCount > burstCapacity) {
                        log.warn("Rate limit exceeded for userId={} on path={} count={}",
                                userId, path, requestCount);
                        return rateLimitExceeded(exchange);
                    }
                    return chain.filter(exchange);
                })
                .onErrorResume(e -> {
                    /*
                     * Redis failure strategy: FAIL OPEN.
                     * If Redis is unavailable, we allow the request through rather than
                     * rejecting it. The reasoning: a brief Redis outage should not take
                     * down the entire platform. The risk: rate limiting is temporarily
                     * disabled, allowing more traffic through.
                     *
                     * Alternative (FAIL CLOSED): reject all requests when Redis is down.
                     * More secure but would cause a platform outage on Redis failure.
                     *
                     * For a flash sale platform, fail-open is the correct choice —
                     * missing some rate limit enforcement for a few seconds is less
                     * harmful than refusing all legitimate users during a Redis blip.
                     */
                    log.error("Redis rate limit check failed for userId={}: {}",
                            userId, e.getMessage());
                    return chain.filter(exchange);
                });
    }

    private Mono<Void> rateLimitExceeded(ServerWebExchange exchange) {
        exchange.getResponse().setStatusCode(HttpStatus.TOO_MANY_REQUESTS);
        exchange.getResponse().getHeaders().setContentType(MediaType.APPLICATION_JSON);
        exchange.getResponse().getHeaders().add("Retry-After", "1");

        String body = """
            {"status":429,"error":"Too Many Requests",\\
            "message":"Rate limit exceeded. Please slow down."}
            """;

        var buffer = exchange.getResponse().bufferFactory()
                .wrap(body.getBytes(StandardCharsets.UTF_8));
        return exchange.getResponse().writeWith(Mono.just(buffer));
    }

    private int getReplenishRate(String path) {
        // Flash sale endpoints get a higher rate limit — users hammer "Buy Now"
        if (path.contains("/flash-sales") || path.contains("/orders")) {
            return rateLimitProps.getFlashSaleReplenishRate();
        }
        return rateLimitProps.getDefaultReplenishRate();
    }

    private int getBurstCapacity(String path) {
        if (path.contains("/flash-sales") || path.contains("/orders")) {
            return rateLimitProps.getFlashSaleBurstCapacity();
        }
        return rateLimitProps.getDefaultBurstCapacity();
    }
}
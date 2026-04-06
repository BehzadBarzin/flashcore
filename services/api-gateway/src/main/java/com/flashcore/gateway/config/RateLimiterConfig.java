package com.flashcore.gateway.config;

import org.springframework.cloud.gateway.filter.ratelimit.KeyResolver;
import org.springframework.cloud.gateway.filter.ratelimit.RedisRateLimiter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import reactor.core.publisher.Mono;

/**
 * Provides beans for Spring Cloud Gateway's built-in Redis rate limiter.
 *
 * ── Why this class exists alongside RateLimitingFilter ──────────────────────
 * The gateway has TWO rate limiting mechanisms. Understanding both — and the
 * deliberate trade-off between them — is the point of this class.
 *
 * APPROACH 1: Built-in RequestRateLimiter GatewayFilter (configured here)
 *   - Applied per-route via .filter(f -> f.requestRateLimiter(...)) in GatewayRoutesConfig
 *   - Uses the Redis token bucket algorithm via RedisRateLimiter
 *   - Identifies the requester via a KeyResolver bean (defined below)
 *   - Tightly integrated with Spring Cloud Gateway internals
 *   - Simple to configure; less flexible to customize per-route dynamically
 *
 * APPROACH 2: Custom GlobalFilter (RateLimitingFilter.java)
 *   - Applied to EVERY route, runs as a GlobalFilter before routing
 *   - Also uses Redis, but with a custom sliding-window counter implementation
 *   - Reads the X-User-Id header injected by JwtAuthenticationFilter
 *   - Can apply different limits per path (flash sale vs normal endpoints)
 *   - Explicit Redis key design: "rl:{userId}:{epochSecond}"
 *
 * This project uses Approach 2 (RateLimitingFilter) as the ACTIVE rate limiter
 * because it gives us per-path flexibility without duplicating the filter
 * configuration on every route definition.
 *
 * This class (Approach 1) is kept because:
 *   1. The beans are required if any route ever uses .requestRateLimiter(...)
 *   2. It demonstrates the canonical Spring Cloud Gateway pattern — important
 *      for developers who inherit simpler gateways without custom GlobalFilters
 *   3. The KeyResolver bean (userKeyResolver) is independently useful — it
 *      is a named bean that can be referenced from YAML route configuration
 *
 * ── How the built-in RedisRateLimiter works ─────────────────────────────────
 * RedisRateLimiter uses a Lua script executed atomically on Redis. The script:
 *   1. Reads the current token count for the key
 *   2. Computes how many tokens to add since the last refill timestamp
 *   3. Clamps to burstCapacity
 *   4. Decrements by 1 if tokens > 0 (allow), or rejects if tokens == 0
 *   5. Writes updated count and timestamp back
 *
 * The Lua script executes atomically (Redis is single-threaded for Lua),
 * so there is no race condition between read and write — unlike the naive
 * INCR + GET approach which has a TOCTOU (time-of-check-time-of-use) window.
 *
 * ── RedisRateLimiter constructor parameters ──────────────────────────────────
 * RedisRateLimiter(defaultReplenishRate, defaultBurstCapacity, requestedTokens)
 *   - defaultReplenishRate:  tokens added per second (steady-state throughput)
 *   - defaultBurstCapacity:  max tokens the bucket can hold (controls burst size)
 *   - requestedTokens:       tokens consumed per request (almost always 1)
 *
 * Example: replenishRate=10, burstCapacity=20
 *   - Steady state: 10 requests/second
 *   - A user who was idle for 2 seconds can make 20 rapid requests at once,
 *     then is throttled back to 10/second
 *   - This is the "leaky bucket from above" model — the bucket fills at a
 *     fixed rate, not as a response to actual idle time (unlike true token bucket)
 *
 * ── Production notes ─────────────────────────────────────────────────────────
 * At production scale, RedisRateLimiter generates two Redis keys per request:
 *   - {keyPrefix}.{key}.tokens (token count)
 *   - {keyPrefix}.{key}.timestamp (last refill time)
 * At 100k rps with 10k unique users, this is 200k Redis operations per second.
 * Redis handles 1M+ ops/second on modern hardware, so this is rarely a bottleneck,
 * but you should monitor Redis memory usage — each user consumes ~100 bytes.
 */
@Configuration
public class RateLimiterConfig {

    /**
     * Identifies the rate limit "bucket owner" for each incoming request.
     *
     * Why KeyResolver returns a Mono<String>?
     * Spring Cloud Gateway is fully reactive. The KeyResolver may need to
     * perform an async operation to determine the key (e.g., a database lookup
     * for a tenant ID). Returning Mono<String> keeps the reactive contract.
     * For our use case, reading an HTTP header is synchronous — we wrap it
     * in Mono.just() to satisfy the contract.
     *
     * Key strategy: X-User-Id header (injected by JwtAuthenticationFilter).
     * This ensures rate limiting is per authenticated user, not per IP address.
     *
     * Why not rate limit by IP?
     * IP-based rate limiting breaks in several real-world scenarios:
     *   - Corporate NAT: thousands of users behind a single IP (all throttled together)
     *   - IPv6 rotation: a single user cycling through different IPv6 addresses
     *   - CDN or reverse proxy: all traffic appears to come from the CDN's IP
     *
     * Using userId means: each user gets their own independent limit regardless
     * of their network configuration. A single corporate network with 1,000 users
     * gets 1,000 × replenishRate throughput, not a single shared limit.
     *
     * Fallback to IP address: if X-User-Id is absent (unauthenticated request to
     * a public route), fall back to the client's remote IP address so that
     * unauthenticated traffic is still rate-limited (prevents credential stuffing,
     * brute-force login attacks, etc.).
     */
    @Bean
    public KeyResolver userKeyResolver() {
        return exchange -> {
            String userId = exchange.getRequest().getHeaders().getFirst("X-User-Id");

            if (userId != null && !userId.isBlank()) {
                // Authenticated request: rate limit by userId (one bucket per user)
                return Mono.just("user:" + userId);
            }

            // Unauthenticated request: rate limit by remote IP address.
            // getRemoteAddress() can return null if the connection was established
            // without a proper socket address (e.g., in some proxy configurations).
            // Mono.empty() signals the rate limiter to skip limiting for this request
            // (fail-open for unauthenticated traffic without a resolvable IP).
            String remoteAddress = exchange.getRequest().getRemoteAddress() != null
                    ? exchange.getRequest().getRemoteAddress().getAddress().getHostAddress()
                    : null;

            return remoteAddress != null
                    ? Mono.just("ip:" + remoteAddress)
                    : Mono.empty(); // No key = no rate limiting for this request
        };
    }

    /**
     * The built-in Redis-backed rate limiter bean.
     *
     * These default values match the RateLimitProperties defaults and application.yaml.
     * If a route uses .requestRateLimiter(c -> c.setRateLimiter(redisRateLimiter())),
     * these values are used unless overridden per-route via route-level metadata.
     *
     * Why define this as a bean instead of inlining `new RedisRateLimiter(10, 20, 1)`
     * in each route?
     * 1. Single source of truth: changing the bean changes all routes at once
     * 2. Testability: the bean can be injected into tests and mocked
     * 3. Observability: Spring Boot auto-configures Micrometer metrics for named beans;
     *    a named RedisRateLimiter bean exposes rate limit metrics under
     *    `spring.cloud.gateway.redis-rate-limiter.*`
     */
    @Bean
    public RedisRateLimiter redisRateLimiter() {
        // replenishRate=10: 10 requests/second per user in steady state
        // burstCapacity=20: up to 20 rapid requests before throttling kicks in
        // requestedTokens=1: each request costs exactly 1 token (standard)
        return new RedisRateLimiter(10, 20, 1);
    }
}


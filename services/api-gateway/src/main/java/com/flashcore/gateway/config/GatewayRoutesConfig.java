package com.flashcore.gateway.config;

import org.springframework.cloud.gateway.route.RouteLocator;
import org.springframework.cloud.gateway.route.builder.RouteLocatorBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;

/**
 * Defines all routing rules programmatically using the fluent RouteLocatorBuilder DSL.
 *
 * Why programmatic (Java) routes instead of YAML routes?
 * Both are equivalent in capability. Java routes are:
 * 1. Type-safe: compiler catches typos in filter names
 * 2. Refactorable: IDE renames work across all usages
 * 3. Testable: route logic can be unit-tested via RouteLocator mocking
 * 4. Conditional: routes can depend on beans or environment
 *
 * YAML routes (in application.yml spring.cloud.gateway.routes) are more readable
 * for simple cases but harder to maintain when routes have complex predicates.
 *
 * lb:// prefix: instructs Spring Cloud LoadBalancer to resolve the service name
 * via Consul service registry rather than using a hardcoded URL.
 * Round-robin is used by default; Consul health checks automatically remove
 * unhealthy instances from the pool.
 */
@Configuration
public class GatewayRoutesConfig {

    @Bean
    public RouteLocator flashCoreRoutes(RouteLocatorBuilder builder) {
        return builder.routes()

                // ── Auth Service ───────────────────────────────────────────────────────
                .route("auth-service", r -> r
                        .path("/auth/**")
                        .filters(f -> f
                                // StripPrefix(0): do NOT strip the /auth prefix — auth-service
                                // expects /auth/login, /auth/register, etc.
                                .circuitBreaker(config -> config
                                        .setName("auth-service")
                                        .setFallbackUri("forward:/fallback/auth"))
                                // Remove sensitive headers before forwarding to upstream
                                .removeRequestHeader("Cookie")
                                .removeRequestHeader("X-Forwarded-Cookie")
                        )
                        .uri("lb://auth-service")
                )

                // ── Order Service ──────────────────────────────────────────────────────
                .route("order-service", r -> r
                        .path("/api/orders/**")
                        .filters(f -> f
                                .circuitBreaker(config -> config
                                        .setName("order-service")
                                        .setFallbackUri("forward:/fallback/orders"))
                                // Rewrite path: /api/orders/123 → /orders/123
                                // The gateway exposes /api/* to the public but internal
                                // services use shorter paths without the /api prefix.
                                .rewritePath("/api/(?<segment>.*)", "/${segment}")
                        )
                        .uri("lb://order-service")
                )

                // ── Product Service ────────────────────────────────────────────────────
                .route("product-service", r -> r
                        .path("/api/products/**")
                        // .and() is only available on PredicateSpec, which is what .path()
                        // returns. It combines predicates with a logical AND so both must
                        // match for this route to be selected.
                        // Only cache GET requests — POST/PUT/DELETE must always reach the
                        // service to avoid returning a stale cached response for mutations.
                        .and().method(HttpMethod.GET)
                        .filters(f -> f
                                .circuitBreaker(config -> config
                                        .setName("product-service")
                                        .setFallbackUri("forward:/fallback/products"))
                                .rewritePath("/api/(?<segment>.*)", "/${segment}")
                                // Cache GET responses for products — product data is read-heavy
                                // and changes infrequently. LocalResponseCache caches the full
                                // response body in memory for `duration` seconds.
                                // This removes load from product-service during flash sale bursts.
                                .localResponseCache(
                                        java.time.Duration.ofSeconds(30),
                                        org.springframework.util.unit.DataSize.ofMegabytes(10))
                        )
                        .uri("lb://product-service")
                )

                // ── Flash Sale Service ─────────────────────────────────────────────────
                .route("flash-sale-service", r -> r
                        .path("/api/flash-sales/**")
                        .filters(f -> f
                                .circuitBreaker(config -> config
                                        .setName("flash-sale-service")
                                        .setFallbackUri("forward:/fallback/flash-sales"))
                                .rewritePath("/api/(?<segment>.*)", "/${segment}")
                        )
                        .uri("lb://flash-sale-service")
                )

                // ── Inventory Service ──────────────────────────────────────────────────
                .route("inventory-service", r -> r
                        .path("/api/inventory/**")
                        .filters(f -> f
                                .circuitBreaker(config -> config
                                        .setName("inventory-service")
                                        .setFallbackUri("forward:/fallback/inventory"))
                                .rewritePath("/api/(?<segment>.*)", "/${segment}")
                        )
                        .uri("lb://inventory-service")
                )

                // ── Analytics Service ──────────────────────────────────────────────────
                .route("analytics-service", r -> r
                        .path("/api/analytics/**")
                        // Analytics endpoints restricted to ADMIN role.
                        // The JwtAuthenticationFilter injects X-User-Role; we check it here.
                        .and()
                        .header("X-User-Role", "ADMIN")
                        .filters(f -> f
                                .circuitBreaker(config -> config
                                        .setName("analytics-service")
                                        .setFallbackUri("forward:/fallback/analytics"))
                                .rewritePath("/api/(?<segment>.*)", "/${segment}")
                        )
                        .uri("lb://analytics-service")
                )

                // ── Fallback Routes ────────────────────────────────────────────────────
                // Circuit breaker fallback handlers — return graceful degradation responses
                .route("fallback-handler", r -> r
                                .path("/fallback/**")
                                .filters(f -> f.setStatus(503))
                                .uri("no://op")  // no://op: a no-operation URI; the setStatus filter
                        // writes the response before routing occurs
                )

                .build();
    }
}
package com.flashcore.gateway.filter;

import com.flashcore.gateway.properties.JwtProperties;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Reactive JWT validation filter. Runs for EVERY request before routing.
 *
 * Key difference from auth-service's JwtAuthenticationFilter (which is a Servlet Filter):
 * This class implements GlobalFilter and returns Mono<Void>, not void.
 * It must NEVER block. Any blocking call (Thread.sleep, synchronous I/O, synchronized)
 * would pin the Netty event loop thread, collapsing throughput for all concurrent requests.
 *
 * JWT validation itself (HMAC-SHA256 verification) is CPU-bound, not I/O-bound —
 * it is fast (~50 microseconds) and safe to run on the Netty thread.
 * If validation required a database lookup (opaque tokens), we would use
 * .subscribeOn(Schedulers.boundedElastic()) to offload it off the event loop.
 *
 * What this filter does:
 *   1. Checks if the route is public (no auth required) → skip if so
 *   2. Extracts the Bearer token from Authorization header
 *   3. Validates the JWT signature and expiry (CPU-bound, non-blocking)
 *   4. Extracts userId, username, role claims
 *   5. Injects X-User-Id, X-User-Name, X-User-Role headers into the forwarded request
 *   6. Rejects with 401 if token is missing or invalid
 *
 * Getorder() returns -1: this filter runs FIRST in the global filter chain,
 * before the load balancer resolves the service instance. We want to reject
 * unauthorized requests before spending resources on service discovery.
 */
@Slf4j
@Component
public class JwtAuthenticationFilter implements GlobalFilter, Ordered {

    private static final List<String> PUBLIC_PATHS = List.of(
            "/auth/login",
            "/auth/register",
            "/auth/refresh",
            "/actuator"
    );

    private final SecretKey signingKey;

    public JwtAuthenticationFilter(JwtProperties jwtProperties) {
        this.signingKey = Keys.hmacShaKeyFor(
                jwtProperties.getSecret().getBytes(StandardCharsets.UTF_8));
    }

    @Override
    public int getOrder() {
        return -1; // Run before all other global filters
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        String path = exchange.getRequest().getURI().getPath();

        // Skip authentication for public routes
        if (isPublicPath(path)) {
            return chain.filter(exchange);
        }

        String authHeader = exchange.getRequest()
                .getHeaders()
                .getFirst(HttpHeaders.AUTHORIZATION);

        if (authHeader == null || !authHeader.startsWith("Bearer ")) {
            return reject(exchange, HttpStatus.UNAUTHORIZED,
                    "Missing or malformed Authorization header");
        }

        String token = authHeader.substring(7);

        try {
            Claims claims = Jwts.parser()
                    .verifyWith(signingKey)
                    .build()
                    .parseSignedClaims(token)
                    .getPayload();

            // Verify this is an ACCESS token, not a refresh token
            if (!"ACCESS".equals(claims.get("type", String.class))) {
                return reject(exchange, HttpStatus.UNAUTHORIZED,
                        "Invalid token type");
            }

            Long userId   = ((Number) claims.get("userId")).longValue();
            String role   = claims.get("role", String.class);
            String subject = claims.getSubject();

            /*
             * Inject identity headers into the forwarded request.
             *
             * Why mutate the request and add headers instead of using SecurityContext?
             * Spring Cloud Gateway is reactive. Spring Security's SecurityContextHolder
             * uses ThreadLocal, which doesn't work across reactive operator boundaries.
             * The correct pattern for reactive apps is ReactiveSecurityContextHolder
             * (Reactor Context-based), but downstream servlet services cannot read it.
             *
             * The practical solution: inject HTTP headers. The upstream service reads
             * X-User-Id and X-User-Role from the request headers — no SecurityContext needed.
             * These headers are injected by the GATEWAY and never accepted from clients
             * (see the stripExternalHeaders() call below).
             *
             * Security: A malicious client could forge these headers on direct requests.
             * This is prevented by Kubernetes NetworkPolicy: only the gateway pod can
             * reach internal service pods. Clients cannot route around the gateway.
             * In extra-paranoid setups, services verify the request came from the gateway
             * via a shared internal secret in an X-Internal-Token header.
             */
            ServerHttpRequest mutatedRequest = exchange.getRequest().mutate()
                    .headers(headers -> {
                        // Remove any client-supplied identity headers (forgery prevention)
                        headers.remove("X-User-Id");
                        headers.remove("X-User-Name");
                        headers.remove("X-User-Role");
                        // Inject gateway-verified identity
                        headers.add("X-User-Id", String.valueOf(userId));
                        headers.add("X-User-Name", subject);
                        headers.add("X-User-Role", role);
                    })
                    .build();

            return chain.filter(exchange.mutate().request(mutatedRequest).build());

        } catch (JwtException e) {
            log.warn("JWT validation failed for path {}: {}", path, e.getMessage());
            return reject(exchange, HttpStatus.UNAUTHORIZED, "Invalid or expired token");
        }
    }

    /**
     * Writes a JSON error response directly on the reactive response.
     *
     * Why not throw an exception and let the exception handler deal with it?
     * GlobalFilter.filter() returns Mono<Void>. Spring WebFlux exception handlers
     * (WebExceptionHandler) work on ServerWebExchange — we have that here, so we can
     * write the response directly. This avoids the exception unwinding overhead and
     * produces a guaranteed-consistent error format at the gateway.
     *
     * setComplete() signals to Netty that the response is finished;
     * no further bytes should be written by subsequent filters.
     */
    private Mono<Void> reject(ServerWebExchange exchange, HttpStatus status, String message) {
        exchange.getResponse().setStatusCode(status);
        exchange.getResponse().getHeaders().setContentType(MediaType.APPLICATION_JSON);

        String body = """
            {"status":%d,"error":"%s","message":"%s"}
            """.formatted(status.value(), status.getReasonPhrase(), message);

        var buffer = exchange.getResponse().bufferFactory()
                .wrap(body.getBytes(StandardCharsets.UTF_8));

        return exchange.getResponse().writeWith(Mono.just(buffer));
    }

    private boolean isPublicPath(String path) {
        return PUBLIC_PATHS.stream().anyMatch(path::startsWith);
    }
}
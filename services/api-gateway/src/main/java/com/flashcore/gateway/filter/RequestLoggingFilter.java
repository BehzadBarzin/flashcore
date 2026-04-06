package com.flashcore.gateway.filter;

import lombok.extern.slf4j.Slf4j;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.time.Instant;

/**
 * Structured access log filter: logs every request with method, path, userId,
 * status code, and latency. Output is JSON (via logback-spring.xml → Loki).
 *
 * Runs LAST in the filter chain (highest order = last before routing).
 * This ensures we log the final status code after all other filters have run
 * (including possible 429 rate limit rejections from RateLimitingFilter).
 *
 * Why structured logging (MDC + JSON) over printf-style log lines?
 * Structured logs are queryable in Grafana/Loki:
 *   {app="api-gateway"} | json | latency_ms > 500
 * This surfaces slow requests without writing custom parsing logic.
 * Unstructured "2026-04-05 12:00:01 GET /api/orders 200 45ms" requires
 * a regex to extract the latency — regex parsing is fragile and slow.
 */
@Slf4j
@Component
public class RequestLoggingFilter implements GlobalFilter, Ordered {

    @Override
    public int getOrder() {
        return 1; // Run after rate limiter (0) and JWT filter (-1)
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        ServerHttpRequest request = exchange.getRequest();
        Instant start = Instant.now();

        String method = request.getMethod().name();
        String path   = request.getURI().getPath();
        String userId = request.getHeaders().getFirst("X-User-Id");
        String traceId = request.getHeaders().getFirst("X-B3-TraceId"); // OTel propagation

        return chain.filter(exchange)
                .doFinally(signalType -> {
                    // doFinally runs after the response is fully written — status is available
                    int status = exchange.getResponse().getStatusCode() != null
                            ? exchange.getResponse().getStatusCode().value()
                            : 0;
                    long latencyMs = Instant.now().toEpochMilli() - start.toEpochMilli();

                    // SLF4J structured log with key=value pairs (parsed by Loki4j as JSON)
                    log.info("method={} path={} status={} latency_ms={} userId={} traceId={}",
                            method, path, status, latencyMs,
                            userId != null ? userId : "anonymous",
                            traceId != null ? traceId : "none");
                });
    }
}
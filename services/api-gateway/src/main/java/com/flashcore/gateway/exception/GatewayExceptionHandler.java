package com.flashcore.gateway.exception;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.web.reactive.error.ErrorWebExceptionHandler;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;
import java.time.Instant;

/**
 * Reactive global exception handler for the API Gateway.
 *
 * ── Why WebExceptionHandler, not @RestControllerAdvice? ─────────────────────
 * @RestControllerAdvice (backed by @ExceptionHandler) is a Spring MVC concept.
 * Spring MVC is servlet-based: each request runs on a dedicated thread, and
 * exceptions propagate synchronously up the call stack to the advice.
 *
 * Spring Cloud Gateway is built on Spring WebFlux + Project Reactor + Netty.
 * There are no servlet threads. Requests are Mono<Void> pipelines; exceptions
 * surface as error signals on the reactive stream, not as thrown exceptions on
 * a thread stack. @ExceptionHandler cannot intercept reactive error signals.
 *
 * WebExceptionHandler is the WebFlux equivalent: it receives the ServerWebExchange
 * and a Throwable (the error signal), then writes an error response reactively.
 *
 * ── @Order(-2): execution order matters ──────────────────────────────────────
 * Spring WebFlux registers a DefaultErrorWebExceptionHandler at @Order(-1) that
 * renders the /error endpoint (Spring Boot's default error page/JSON).
 * We use @Order(-2) to run BEFORE DefaultErrorWebExceptionHandler and take
 * ownership of the error response. If our handler returns Mono.empty(), the
 * default handler gets a second chance.
 *
 * If we used @Order(1) (after the default), our handler would never execute
 * because DefaultErrorWebExceptionHandler would have already committed the response.
 * Once a response is committed (headers written), no other handler can write to it —
 * Netty ignores further writes after the response is flushed.
 *
 * ── What errors does this handler catch? ────────────────────────────────────
 * Errors that occur in the WebFlux filter chain and are NOT already handled
 * by writing directly to the response (as JwtAuthenticationFilter does):
 *
 *   - ResponseStatusException: thrown by Spring WebFlux itself for routing errors
 *     e.g., "No matching route found" → 404
 *   - Circuit breaker open fallback failures (when the /fallback route also fails)
 *   - Unexpected NullPointerException or RuntimeException in a filter
 *   - Connection refused to upstream (if the circuit breaker is not configured)
 *
 * Errors ALREADY handled by their respective filters:
 *   - 401 Unauthorized (JwtAuthenticationFilter writes the response directly)
 *   - 429 Too Many Requests (RateLimitingFilter writes the response directly)
 *   - 503 Service Unavailable (GatewayRoutesConfig fallback route handles circuit open)
 *
 * ── Why not just let DefaultErrorWebExceptionHandler deal with everything? ──
 * DefaultErrorWebExceptionHandler returns Spring Boot's error JSON format, which
 * includes fields like "trace" (full stack trace) in development mode. Exposing
 * stack traces in production API responses is a security risk (information leakage).
 * Our handler never exposes internal stack traces — only a generic error message.
 *
 * Additionally, DefaultErrorWebExceptionHandler's JSON structure does not match
 * the error format our filters and JwtAuthenticationFilter produce. A consistent
 * error schema across all gateway responses makes client error handling simpler.
 */
@Slf4j
@Order(-2)
@Component
public class GatewayExceptionHandler implements ErrorWebExceptionHandler {

    @Override
    public Mono<Void> handle(ServerWebExchange exchange, Throwable ex) {
        /*
         * If the response is already committed (headers sent), we cannot write
         * a new response — doing so would corrupt the HTTP stream.
         * Return Mono.error(ex) to propagate the error to Netty, which will
         * close the connection. This is the correct behavior for already-committed responses.
         */
        if (exchange.getResponse().isCommitted()) {
            return Mono.error(ex);
        }

        HttpStatus status;
        String message;

        if (ex instanceof ResponseStatusException responseStatusException) {
            /*
             * ResponseStatusException carries an HTTP status code and a reason.
             * Spring WebFlux throws this for:
             *   - 404: no route matched the request path
             *   - 405: method not allowed for the matched route
             *   - 503: upstream service unavailable (after circuit breaker exhausts retries)
             *
             * We extract the status from the exception rather than defaulting to 500,
             * because the exception explicitly describes the correct HTTP semantics.
             * Turning a 404 into a 500 would confuse clients and pollute error metrics.
             */
            status = HttpStatus.valueOf(responseStatusException.getStatusCode().value());
            message = responseStatusException.getReason() != null
                    ? responseStatusException.getReason()
                    : status.getReasonPhrase();

            // 404 "No matching route" is expected traffic (bots, typos) — log at DEBUG
            // to avoid flooding the error log with noise.
            if (status == HttpStatus.NOT_FOUND) {
                log.debug("No route found: {} {}", exchange.getRequest().getMethod(),
                        exchange.getRequest().getURI().getPath());
            } else {
                log.warn("Gateway routing error [{}]: {} — path: {}",
                        status.value(), message, exchange.getRequest().getURI().getPath());
            }

        } else {
            /*
             * Unexpected exception: a bug in a filter, an unhandled reactive operator
             * error, or a dependency failure that was not wrapped in ResponseStatusException.
             *
             * Always log at ERROR with the full stack trace so it appears in Loki/Grafana
             * with all the context needed for debugging. We do NOT expose the exception
             * message to the client — it may contain internal details (class names,
             * database column names, internal URLs) that would aid an attacker.
             */
            status = HttpStatus.INTERNAL_SERVER_ERROR;
            message = "An unexpected error occurred. Please try again later.";
            log.error("Unhandled gateway exception on {} {}: {}",
                    exchange.getRequest().getMethod(),
                    exchange.getRequest().getURI().getPath(),
                    ex.getMessage(), ex);
        }

        return writeErrorResponse(exchange, status, message);
    }

    /**
     * Writes a JSON error response directly to the reactive HTTP response.
     *
     * Why build the JSON string manually instead of using Jackson ObjectMapper?
     * The error handler must be as simple as possible — it is the last line of
     * defense. If Jackson is misconfigured or throws, we would get a recursive
     * error handling loop (exception in the exception handler).
     * A hand-built JSON string for a fixed schema has no runtime dependencies
     * and cannot fail for JSON-related reasons.
     *
     * The response format matches the format used by JwtAuthenticationFilter and
     * RateLimitingFilter:
     *   {"status":404,"error":"Not Found","message":"...","timestamp":"..."}
     *
     * This consistency is important: clients (frontend code, API consumers) should
     * be able to handle all gateway errors with a single error response parser.
     */
    private Mono<Void> writeErrorResponse(ServerWebExchange exchange,
                                          HttpStatus status, String message) {
        exchange.getResponse().setStatusCode(status);
        exchange.getResponse().getHeaders().setContentType(MediaType.APPLICATION_JSON);

        // ISO-8601 timestamp for client-side logging and correlation with server logs
        String timestamp = Instant.now().toString();

        String body = """
                {"status":%d,"error":"%s","message":"%s","timestamp":"%s"}
                """.formatted(
                status.value(),
                status.getReasonPhrase(),
                escapeJson(message),
                timestamp
        ).trim();

        var buffer = exchange.getResponse()
                .bufferFactory()
                .wrap(body.getBytes(StandardCharsets.UTF_8));

        return exchange.getResponse().writeWith(Mono.just(buffer));
    }

    /**
     * Minimal JSON string escaping for the message field.
     *
     * We only escape the characters that would break JSON parsing:
     *   - Double quotes (would prematurely close the string)
     *   - Backslashes (escape character in JSON)
     *   - Control characters (invalid in JSON strings per RFC 8259)
     *
     * We do NOT use a full JSON library here intentionally — see writeErrorResponse.
     * The message field comes from ResponseStatusException.getReason() or our own
     * hardcoded strings, which are safe. This escaping is a belt-and-suspenders
     * measure against edge cases in third-party exception messages.
     */
    private String escapeJson(String input) {
        if (input == null) return "";
        return input
                .replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\n")
                .replace("\r", "\\r")
                .replace("\t", "\\t");
    }
}


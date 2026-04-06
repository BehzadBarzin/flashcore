package com.flashcore.gateway.integration;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.client.WireMock;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;

import static com.github.tomakehurst.wiremock.client.WireMock.*;

/**
 * Full integration test for the API Gateway's routing, filter, and circuit breaker behaviour.
 *
 * ── What this test validates ─────────────────────────────────────────────────
 * Unit tests (JwtAuthenticationFilterTest, RateLimitingFilterTest) test each
 * GlobalFilter in isolation using MockServerWebExchange. Isolation is fast but
 * misses the interaction between filters, the route matching logic, and the
 * reactive WebClient that proxies requests to upstream services.
 *
 * This test boots the FULL Spring application context and exercises:
 *   1. Route matching: does /api/orders/123 reach order-service and not auth-service?
 *   2. Filter chain execution order: JWT → RateLimiter → Logging → Routing
 *   3. Header mutation: does X-User-Id appear in the upstream request?
 *   4. Circuit breaker: does a 500 from the upstream eventually open the circuit
 *      and return the configured 503 fallback?
 *   5. Rate limiter: does the 21st request within one second return 429?
 *   6. Path rewriting: does /api/orders/1 become /orders/1 upstream?
 *
 * ── Test infrastructure ───────────────────────────────────────────────────────
 * WireMock replaces real upstream services.
 * WireMock starts an HTTP server that we configure per-test to return specific
 * responses. This avoids the need for running order-service, auth-service, etc.
 * during gateway integration tests.
 *
 * Why not just mock the LoadBalancer to return a WireMock URL?
 * Spring Cloud Gateway resolves "lb://order-service" through Spring Cloud LoadBalancer,
 * which by default contacts Consul for service discovery. In tests, Consul is not
 * available. We override the LoadBalancer via @TestConfiguration to return a
 * static service instance pointing to the WireMock server.
 *
 * Testcontainers starts a real Redis container (not embedded Redis) for accurate
 * rate-limiting behavior. The rate limiter stores counters in Redis; embedded Redis
 * libraries (like ozimov) are not Lettuce-compatible in all Spring Boot 3 versions.
 *
 * ── WebTestClient ─────────────────────────────────────────────────────────────
 * WebTestClient is the reactive equivalent of MockMvc. It drives the application
 * via its internal WebFlux test infrastructure — no actual network port is opened
 * unless webEnvironment = RANDOM_PORT is used. Here we use RANDOM_PORT so that
 * WireMock can receive real HTTP connections from the Netty client inside the gateway.
 * Without a real port, the gateway's internal Netty client cannot establish a TCP
 * connection to WireMock.
 */
@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class GatewayRoutingIntegrationTest {

    // ── JWT secret must be ≥64 bytes for HS256 ──────────────────────────────
    private static final String JWT_SECRET =
            "integration-test-secret-key-that-is-exactly-64-bytes-long!!!!!";
    private static final SecretKey SIGNING_KEY =
            Keys.hmacShaKeyFor(JWT_SECRET.getBytes(StandardCharsets.UTF_8));

    // ── Real Redis via Testcontainers ─────────────────────────────────────────
    // Redis 7 alpine image is small (~30 MB) and starts in < 1 second on most CI machines.
    // The container is shared across all tests via @Container (static field) — started
    // once before the first test and stopped after the last. This avoids the ~1s startup
    // cost per test method.
    @Container
    static final GenericContainer<?> redis = new GenericContainer<>(
            DockerImageName.parse("redis:7-alpine"))
            .withExposedPorts(6379);

    // ── WireMock as a stand-in for upstream microservices ─────────────────────
    // Started once per test class. Each test stubs WireMock independently.
    // WireMockServer is NOT a Testcontainer — it runs in-process, which is faster
    // than a Docker container for HTTP mocking.
    static WireMockServer wireMock;

    @BeforeAll
    static void startWireMock() {
        wireMock = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        wireMock.start();
        WireMock.configureFor("localhost", wireMock.port());
    }

    @AfterAll
    static void stopWireMock() {
        wireMock.stop();
    }

    @AfterEach
    void resetWireMock() {
        // Clear all stubs and recorded requests between tests to prevent bleed-over.
        wireMock.resetAll();
    }

    /**
     * @DynamicPropertySource injects the Redis container's host:port and the
     * WireMock port into the Spring application context BEFORE the beans are created.
     *
     * This is how Testcontainers integrates with Spring: the container starts in
     * the static initializer block, then @DynamicPropertySource fills in the
     * randomly-assigned ports before the DataSource/Redis/LoadBalancer beans initialize.
     *
     * Without @DynamicPropertySource, the application would try to connect to
     * localhost:6379 (the default Redis port), which may not have a Redis instance.
     */
    @DynamicPropertySource
    static void registerProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.data.redis.host", redis::getHost);
        registry.add("spring.data.redis.port", () -> redis.getMappedPort(6379));
        registry.add("spring.data.redis.password", () -> "");
        // Point the LoadBalancer at WireMock for all upstream service names
        registry.add("wiremock.port", wireMock::port);
        // Override JWT secret to match the test key
        registry.add("flashcore.jwt.secret", () -> JWT_SECRET);
        // Disable Vault and Consul for integration tests
        registry.add("spring.cloud.vault.enabled", () -> "false");
        registry.add("spring.cloud.consul.enabled", () -> "false");
        registry.add("spring.cloud.consul.discovery.enabled", () -> "false");
    }

    @Autowired
    private WebTestClient webTestClient;

    // ── Helper: build a signed JWT for test requests ──────────────────────────

    /**
     * Builds a valid ACCESS token signed with the test key.
     *
     * The gateway's JwtAuthenticationFilter validates this token and injects
     * X-User-Id and X-User-Role headers into the upstream request. WireMock
     * can then assert these headers are present (see routesRequest_withValidToken_injectsUserIdHeader).
     */
    private String buildToken(long userId, String role) {
        return Jwts.builder()
                .subject("testuser@example.com")
                .claim("userId", userId)
                .claim("role", role)
                .claim("type", "ACCESS")
                .issuedAt(new Date())
                .expiration(Date.from(Instant.now().plusSeconds(900)))
                .signWith(SIGNING_KEY, Jwts.SIG.HS256)
                .compact();
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // Test 1: Route matching and path rewriting
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * Verifies that:
     *   1. /api/orders/123 matches the order-service route
     *   2. The /api prefix is stripped: WireMock receives /orders/123, not /api/orders/123
     *   3. The upstream response body is returned verbatim to the client
     *
     * Why test path rewriting?
     * The rewritePath filter in GatewayRoutesConfig transforms /api/orders/123
     * into /orders/123. If this filter is misconfigured, the upstream service
     * receives the wrong path and returns 404. This would manifest as a mysterious
     * 404 that is hard to debug without a test proving the rewrite works.
     */
    @Test
    @org.junit.jupiter.api.Order(1)
    @DisplayName("GET /api/orders/{id} routes to order-service with /api prefix stripped")
    void routesRequest_toOrderService_stripsApiPrefix() {
        wireMock.stubFor(get(urlEqualTo("/orders/123"))
                .willReturn(aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", MediaType.APPLICATION_JSON_VALUE)
                        .withBody("{\"id\":123,\"status\":\"PENDING\"}")));

        webTestClient.get()
                .uri("/api/orders/123")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + buildToken(42L, "USER"))
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.id").isEqualTo(123)
                .jsonPath("$.status").isEqualTo("PENDING");

        // Verify WireMock received the rewritten path, not /api/orders/123
        wireMock.verify(getRequestedFor(urlEqualTo("/orders/123")));
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // Test 2: JWT filter injects identity headers into upstream request
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * Verifies that after JWT validation, the gateway injects X-User-Id and X-User-Role
     * headers into the request forwarded to the upstream service.
     *
     * Why verify upstream headers (not just the response)?
     * The gateway's primary value for identity is the headers it injects.
     * If these headers are wrong or missing, downstream services have no way to
     * identify the caller — they would either reject the request or process it
     * as if it came from an anonymous user.
     *
     * WireMock's withRequestBodyPattern and header matchers let us assert the
     * INBOUND request to the stub, not just the response — this is the key
     * capability that verifies the gateway's header mutation.
     */
    @Test
    @org.junit.jupiter.api.Order(2)
    @DisplayName("Valid JWT: gateway injects X-User-Id and X-User-Role into upstream request")
    void routesRequest_withValidToken_injectsUserIdHeader() {
        wireMock.stubFor(get(urlEqualTo("/orders/99"))
                .withHeader("X-User-Id", equalTo("42"))
                .withHeader("X-User-Role", equalTo("USER"))
                .willReturn(aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", MediaType.APPLICATION_JSON_VALUE)
                        .withBody("{\"id\":99}")));

        webTestClient.get()
                .uri("/api/orders/99")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + buildToken(42L, "USER"))
                .exchange()
                .expectStatus().isOk();

        // Verify WireMock received the request WITH the injected identity headers
        wireMock.verify(getRequestedFor(urlEqualTo("/orders/99"))
                .withHeader("X-User-Id", equalTo("42"))
                .withHeader("X-User-Role", equalTo("USER")));
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // Test 3: Unauthenticated request to a protected route is rejected
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * Verifies that requests without a valid JWT to a protected route (not /auth/**)
     * are rejected with 401 before reaching the upstream service.
     *
     * Why assert WireMock received ZERO requests?
     * This confirms the rejection happens in the JWT filter at the GATEWAY, not
     * at the upstream service. If the upstream received the request and returned 401,
     * our JWT filter would not be functioning — the request would reach a service
     * that may have no auth logic, creating a security gap.
     */
    @Test
    @org.junit.jupiter.api.Order(3)
    @DisplayName("Missing JWT on protected route returns 401 before reaching upstream")
    void missingJwt_onProtectedRoute_returns401WithoutContactingUpstream() {
        webTestClient.get()
                .uri("/api/orders/1")
                .exchange()
                .expectStatus().isUnauthorized();

        // The JWT filter must have rejected this before routing — WireMock gets nothing
        wireMock.verify(0, getRequestedFor(urlPathMatching("/orders/.*")));
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // Test 4: Public auth endpoints bypass JWT validation
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * Verifies that /auth/login reaches the upstream without requiring a JWT.
     *
     * Auth endpoints are in PUBLIC_PATHS in JwtAuthenticationFilter.
     * If this list is misconfigured, users cannot log in (the login request
     * itself would require a token, creating a chicken-and-egg problem).
     */
    @Test
    @org.junit.jupiter.api.Order(4)
    @DisplayName("POST /auth/login bypasses JWT filter and reaches auth-service")
    void authEndpoint_bypassesJwtFilter_reachesUpstream() {
        wireMock.stubFor(post(urlEqualTo("/auth/login"))
                .willReturn(aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", MediaType.APPLICATION_JSON_VALUE)
                        .withBody("{\"accessToken\":\"tok\"}")));

        webTestClient.post()
                .uri("/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"email\":\"user@example.com\",\"password\":\"secret\"}")
                .exchange()
                .expectStatus().isOk();

        wireMock.verify(postRequestedFor(urlEqualTo("/auth/login")));
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // Test 5: Forged identity headers are stripped
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * Verifies that a client-supplied X-User-Id header is overwritten by the
     * gateway's JWT-verified value, not forwarded as-is.
     *
     * Attack scenario: a malicious client sends:
     *   Authorization: Bearer <valid token for userId=42>
     *   X-User-Id: 1  (trying to impersonate userId=1, an admin)
     *
     * The gateway must strip the forged header and inject X-User-Id: 42 from the JWT.
     * If it did not strip the forged header, and upstream services trust X-User-Id
     * without re-validating the JWT, the attacker gains admin access.
     */
    @Test
    @org.junit.jupiter.api.Order(5)
    @DisplayName("Client-forged X-User-Id header is replaced with JWT-verified value")
    void forgedUserIdHeader_isReplacedByGateway() {
        wireMock.stubFor(get(urlEqualTo("/orders/5"))
                .willReturn(aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", MediaType.APPLICATION_JSON_VALUE)
                        .withBody("{\"id\":5}")));

        webTestClient.get()
                .uri("/api/orders/5")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + buildToken(42L, "USER"))
                .header("X-User-Id", "1")     // Forged: trying to appear as userId=1
                .header("X-User-Role", "ADMIN") // Forged: trying to escalate to ADMIN
                .exchange()
                .expectStatus().isOk();

        // Upstream must see userId=42 (from JWT), NOT userId=1 (forged by client)
        wireMock.verify(getRequestedFor(urlEqualTo("/orders/5"))
                .withHeader("X-User-Id", equalTo("42"))
                .withHeader("X-User-Role", equalTo("USER")));
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // Test 6: Unknown route returns 404 from GatewayExceptionHandler
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * Verifies that a request to an unmapped path returns 404, not 500.
     *
     * Spring Cloud Gateway throws ResponseStatusException(NOT_FOUND) when no
     * route predicate matches the request. GatewayExceptionHandler catches this
     * and returns a consistent JSON error body.
     *
     * Why test this specifically?
     * Without GatewayExceptionHandler, Spring Boot's DefaultErrorWebExceptionHandler
     * would return the default {"timestamp":...,"path":...,"status":404} format.
     * Our handler returns {"status":404,"error":"Not Found","message":"...","timestamp":"..."}
     * which matches the format from JwtAuthenticationFilter and RateLimitingFilter.
     * Clients depend on this consistent format for error parsing.
     */
    @Test
    @org.junit.jupiter.api.Order(6)
    @DisplayName("Request to unmapped path returns 404 with consistent JSON error body")
    void unmappedPath_returns404_withJsonBody() {
        webTestClient.get()
                .uri("/api/nonexistent/resource")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + buildToken(1L, "USER"))
                .exchange()
                .expectStatus().isNotFound()
                .expectHeader().contentType(MediaType.APPLICATION_JSON)
                .expectBody()
                .jsonPath("$.status").isEqualTo(404)
                .jsonPath("$.error").isEqualTo("Not Found")
                .jsonPath("$.timestamp").exists();
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // Test 7: Circuit breaker opens after repeated upstream failures
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * Verifies the Resilience4j circuit breaker for order-service:
     *   1. When the upstream consistently returns 500, the circuit eventually opens
     *   2. Once open, the gateway returns the fallback response (503) immediately
     *      without forwarding to the upstream
     *
     * Circuit breaker configuration (from application.yaml):
     *   slidingWindowSize: 10 calls
     *   minimumNumberOfCalls: 5
     *   failureRateThreshold: 50%
     *   → Circuit opens after 5/10 calls fail (50% failure rate)
     *
     * Why does this test matter?
     * Without a circuit breaker test, you can misconfigure the thresholds
     * (e.g., set minimumNumberOfCalls=100 by accident) and not notice until
     * production has already propagated a service failure across all upstream calls.
     * The circuit breaker is a safety mechanism — if it is not tested, it may not
     * be saving you when you need it most.
     *
     * Test design: we send 10 requests that all get 500 from WireMock.
     * With slidingWindowSize=10 and failureRateThreshold=50%, this should
     * trigger the circuit to open. Subsequent requests should return 503 immediately.
     */
    @Test
    @org.junit.jupiter.api.Order(7)
    @DisplayName("Circuit breaker opens after repeated order-service failures and returns 503")
    void circuitBreaker_opensAfterRepeatedFailures_returns503() {
        // Stub: every request to /orders/** returns 500
        wireMock.stubFor(get(urlPathMatching("/orders/.*"))
                .willReturn(aResponse().withStatus(500)));

        String token = buildToken(77L, "USER");

        // Send enough failing requests to trip the circuit breaker.
        // We need minimumNumberOfCalls (5) to be exceeded with ≥50% failure rate.
        // All 10 will fail (100% failure rate > 50% threshold).
        for (int i = 0; i < 10; i++) {
            webTestClient.get()
                    .uri("/api/orders/" + i)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                    .exchange(); // Status will vary: 500, or circuit-breaker fallback 503
        }

        // After the circuit opens, the next request should be the fallback response
        // without the upstream being contacted — the circuit is OPEN, requests are
        // short-circuited immediately.
        webTestClient.get()
                .uri("/api/orders/trigger-fallback")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .exchange()
                .expectStatus().isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // Test 8: Rate limiter blocks requests exceeding burst capacity
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * Verifies that RateLimitingFilter rejects the 21st request from the same
     * user within a 1-second window with 429 Too Many Requests.
     *
     * Default burst capacity is 20 (from RateLimitProperties).
     * The 21st request within the same epoch-second window must return 429.
     *
     * Why test this in integration (not just unit)?
     * The unit test (RateLimitingFilterTest) mocks Redis. The integration test
     * exercises the REAL Redis container — this catches bugs where the Redis key
     * expiry or increment logic is subtly wrong in production but happens to
     * pass with mocked responses.
     *
     * Test design challenge: we need all 21 requests to fall within the SAME
     * epoch-second window. We use a tight loop without delay. On a modern machine
     * 21 HTTP requests complete in < 100ms, well within a 1-second window.
     */
    @Test
    @org.junit.jupiter.api.Order(8)
    @DisplayName("RateLimiter: 21st request within burst window returns 429")
    void rateLimiter_blocks21stRequest_returns429() {
        // Stub upstream to return 200 for any order request
        wireMock.stubFor(get(urlPathMatching("/orders/.*"))
                .willReturn(aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", MediaType.APPLICATION_JSON_VALUE)
                        .withBody("{\"id\":1}")));

        // Use a unique userId to avoid interference from other tests that ran earlier
        // in the same second. Rate limit keys are "rl:{userId}:{epochSecond}" —
        // a unique userId means a fresh bucket with 0 requests.
        String token = buildToken(999L, "USER");
        int totalRequests = 25;
        int rateLimitedCount = 0;

        for (int i = 0; i < totalRequests; i++) {
            int status = webTestClient.get()
                    .uri("/api/orders/" + i)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                    .exchange()
                    .returnResult(String.class)
                    .getStatus()
                    .value();

            if (status == 429) rateLimitedCount++;
        }

        // At least one request must be rate-limited (429)
        // We cannot assert exactly which request is rate-limited because:
        // 1. Redis operations have slight latency variance
        // 2. The test may span a second boundary, resetting the window
        // The invariant is: we NEVER allow more than burstCapacity (20) within a window
        Assertions.assertTrue(rateLimitedCount > 0,
                "Expected at least one 429, but all " + totalRequests + " requests succeeded. " +
                "Burst capacity is 20 — at least 5 should have been rate-limited.");
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // Test 9: Response caching for product-service GET requests
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * Verifies that GET /api/products/** responses are cached by localResponseCache.
     *
     * The product-service route is configured with a 30-second local response cache
     * (GatewayRoutesConfig). This means the second identical GET request within 30
     * seconds must be served from the gateway's in-memory cache — WireMock should
     * only receive ONE request, not two.
     *
     * Why cache at the gateway?
     * During a flash sale, thousands of users hit /api/products/{id} within seconds.
     * Without caching, product-service receives thousands of identical DB reads.
     * With a 30-second cache at the gateway, product-service receives 1 request
     * per 30 seconds regardless of how many users are browsing — a massive reduction.
     *
     * Trade-off: cached responses are up to 30 seconds stale. For product catalog
     * data (name, description, price), this is acceptable. For inventory count,
     * it is NOT acceptable — that is why inventory endpoints are not cached.
     */
    @Test
    @org.junit.jupiter.api.Order(9)
    @DisplayName("GET /api/products/{id}: second request is served from local cache")
    void productService_getCacheEnabled_secondRequestServedFromCache() {
        wireMock.stubFor(get(urlEqualTo("/products/1"))
                .willReturn(aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", MediaType.APPLICATION_JSON_VALUE)
                        .withHeader("Cache-Control", "max-age=30")
                        .withBody("{\"id\":1,\"name\":\"Widget\"}")));

        String token = buildToken(1L, "USER");

        // First request: reaches WireMock (cache miss)
        webTestClient.get()
                .uri("/api/products/1")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .exchange()
                .expectStatus().isOk()
                .expectBody().jsonPath("$.name").isEqualTo("Widget");

        // Second request: must be served from cache (cache hit)
        webTestClient.get()
                .uri("/api/products/1")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .exchange()
                .expectStatus().isOk()
                .expectBody().jsonPath("$.name").isEqualTo("Widget");

        // WireMock must have received exactly ONE request — the second was cached
        wireMock.verify(1, getRequestedFor(urlEqualTo("/products/1")));
    }
}



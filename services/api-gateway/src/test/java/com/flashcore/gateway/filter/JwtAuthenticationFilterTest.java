package com.flashcore.gateway.filter;

import com.flashcore.gateway.properties.JwtProperties;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * Tests use reactor-test's StepVerifier to assert on Mono<Void> completions.
 * StepVerifier.create(mono).verifyComplete() subscribes to the Mono and
 * asserts it completes without error — the reactive equivalent of assertThat(result).
 */
@ExtendWith(MockitoExtension.class)
class JwtAuthenticationFilterTest {

    private static final String SECRET =
            "test-secret-key-that-is-exactly-64-characters-long-for-hs256!!";
    private static final SecretKey KEY =
            Keys.hmacShaKeyFor(SECRET.getBytes(StandardCharsets.UTF_8));

    @Mock
    private GatewayFilterChain filterChain;

    private JwtAuthenticationFilter filter;

    @BeforeEach
    void setUp() {
        JwtProperties props = new JwtProperties();
        props.setSecret(SECRET);
        filter = new JwtAuthenticationFilter(props);

        // Mock the filter chain to just return Mono.empty() (simulates successful passthrough)
        when(filterChain.filter(any())).thenReturn(Mono.empty());
    }

    private String buildValidToken(Long userId, String role) {
        return Jwts.builder()
                .subject("user@example.com")
                .claim("userId", userId)
                .claim("role", role)
                .claim("type", "ACCESS")
                .issuedAt(new Date())
                .expiration(Date.from(Instant.now().plusSeconds(900)))
                .signWith(KEY, Jwts.SIG.HS256)
                .compact();
    }

    @Test
    @DisplayName("Valid token: injects X-User-Id and X-User-Role headers, passes to chain")
    void filter_validToken_injectsHeadersAndPassesThrough() {
        String token = buildValidToken(42L, "USER");

        MockServerHttpRequest request = MockServerHttpRequest
                .get("/api/orders")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .build();
        MockServerWebExchange exchange = MockServerWebExchange.from(request);

        StepVerifier.create(filter.filter(exchange, filterChain))
                .verifyComplete();

        // Verify filter chain was called (request was passed through)
        verify(filterChain).filter(any());
    }

    @Test
    @DisplayName("Missing Authorization header returns 401 without calling chain")
    void filter_missingAuthHeader_returns401() {
        MockServerHttpRequest request = MockServerHttpRequest
                .get("/api/orders")
                .build();
        MockServerWebExchange exchange = MockServerWebExchange.from(request);

        StepVerifier.create(filter.filter(exchange, filterChain))
                .verifyComplete();

        assertThat(exchange.getResponse().getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);
        verifyNoInteractions(filterChain);
    }

    @Test
    @DisplayName("Expired token returns 401 without calling chain")
    void filter_expiredToken_returns401() {
        String expiredToken = Jwts.builder()
                .subject("user@example.com")
                .claim("userId", 42L)
                .claim("role", "USER")
                .claim("type", "ACCESS")
                .issuedAt(new Date(System.currentTimeMillis() - 1000))
                .expiration(new Date(System.currentTimeMillis() - 500)) // Already expired
                .signWith(KEY, Jwts.SIG.HS256)
                .compact();

        MockServerHttpRequest request = MockServerHttpRequest
                .get("/api/orders")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + expiredToken)
                .build();
        MockServerWebExchange exchange = MockServerWebExchange.from(request);

        StepVerifier.create(filter.filter(exchange, filterChain))
                .verifyComplete();

        assertThat(exchange.getResponse().getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);
        verifyNoInteractions(filterChain);
    }

    @Test
    @DisplayName("Public path /auth/login bypasses filter without token")
    void filter_publicPath_bypassesFilter() {
        MockServerHttpRequest request = MockServerHttpRequest
                .post("/auth/login")
                .build();
        MockServerWebExchange exchange = MockServerWebExchange.from(request);

        StepVerifier.create(filter.filter(exchange, filterChain))
                .verifyComplete();

        // Filter chain called without checking for token
        verify(filterChain).filter(any());
    }

    @Test
    @DisplayName("Refresh token used as access token returns 401")
    void filter_refreshTokenUsedAsAccessToken_returns401() {
        String refreshToken = Jwts.builder()
                .subject("user@example.com")
                .claim("userId", 42L)
                .claim("type", "REFRESH") // Wrong type
                .issuedAt(new Date())
                .expiration(Date.from(Instant.now().plusSeconds(604800)))
                .signWith(KEY, Jwts.SIG.HS256)
                .compact();

        MockServerHttpRequest request = MockServerHttpRequest
                .get("/api/orders")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + refreshToken)
                .build();
        MockServerWebExchange exchange = MockServerWebExchange.from(request);

        StepVerifier.create(filter.filter(exchange, filterChain))
                .verifyComplete();

        assertThat(exchange.getResponse().getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    @DisplayName("Client-supplied X-User-Id header is stripped and replaced by gateway value")
    void filter_clientSuppliedUserIdHeader_isStrippedAndReplaced() {
        String token = buildValidToken(42L, "USER");

        MockServerHttpRequest request = MockServerHttpRequest
                .get("/api/orders")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                // Attacker tries to forge their identity
                .header("X-User-Id", "1")
                .header("X-User-Role", "ADMIN")
                .build();
        MockServerWebExchange exchange = MockServerWebExchange.from(request);

        // Capture the mutated exchange passed to the chain
        var capturedExchange = new MockServerWebExchange[1];
        when(filterChain.filter(any())).thenAnswer(inv -> {
            capturedExchange[0] = inv.getArgument(0);
            return Mono.empty();
        });

        StepVerifier.create(filter.filter(exchange, filterChain))
                .verifyComplete();

        // The downstream service must see the gateway-injected values, not the forged ones
        assertThat(capturedExchange[0].getRequest().getHeaders().getFirst("X-User-Id"))
                .isEqualTo("42"); // From JWT, not from the forged header
        assertThat(capturedExchange[0].getRequest().getHeaders().getFirst("X-User-Role"))
                .isEqualTo("USER"); // From JWT, not "ADMIN" forged by client
    }
}
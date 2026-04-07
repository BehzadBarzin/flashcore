package com.flashcore.order.config;

import com.flashcore.order.filter.JwtAuthenticationFilter;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

/**
 * Security configuration for the order-service.
 *
 * The order-service has NO public endpoints — every operation (create order,
 * view orders, cancel order) requires an authenticated user. This is by design:
 * orders are financial records and must always be tied to a verified identity.
 *
 * Unlike product-service (which permits GET reads without auth) or inventory-service
 * (which permits stock reads for the storefront), the order-service applies
 * .anyRequest().authenticated() with no exceptions beyond infrastructure endpoints.
 *
 * ── How authentication works in this service ────────────────────────────────
 * The API gateway validates the JWT and injects X-User-Id and X-User-Role
 * headers before forwarding requests here. JwtAuthenticationFilter reads those
 * headers and populates the Spring SecurityContext. This service therefore:
 *   - Does NOT validate JWT signatures (the gateway already did that)
 *   - Does NOT contact auth-service (no inter-service call on the hot path)
 *   - Trusts the X-User-Id header because it arrives from inside the cluster,
 *     where only the gateway can reach this service (Kubernetes NetworkPolicy)
 *
 * ── Why @EnableMethodSecurity? ───────────────────────────────────────────────
 * URL-level rules (anyRequest().authenticated()) only verify that a user is
 * logged in — not WHICH user. Orders are user-specific: userId=42 must not be
 * able to read or cancel orders belonging to userId=99.
 *
 * @PreAuthorize on service methods enforces ownership checks, e.g.:
 *   @PreAuthorize("#userId == authentication.principal")
 * Without @EnableMethodSecurity, this annotation is parsed but silently ignored,
 * leaving a security hole where any authenticated user can access any order.
 */
@Configuration
@EnableWebSecurity
@EnableMethodSecurity
@RequiredArgsConstructor
public class SecurityConfig {

    private final JwtAuthenticationFilter jwtAuthenticationFilter;

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        return http
                // Disable CSRF: stateless REST API using JWT, no browser session cookies.
                // CSRF attacks rely on the browser automatically sending session cookies
                // with cross-origin requests — there are no session cookies here.
                .csrf(AbstractHttpConfigurer::disable)

                // Stateless session policy: Spring Security must not create or consult
                // an HttpSession. If a session were created, horizontal scaling would
                // break — a second request routed to a different pod would find no
                // session and reject the user, despite a valid JWT.
                .sessionManagement(session ->
                        session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))

                .authorizeHttpRequests(auth -> auth
                        // Actuator health/info: must be reachable by Kubernetes liveness
                        // and readiness probes without credentials. Prometheus metrics
                        // (/actuator/prometheus) are intentionally NOT permitted here —
                        // they expose internal counters and should only be scraped from
                        // within the cluster, not by anonymous external requests.
                        .requestMatchers("/actuator/health", "/actuator/info").permitAll()

                        // All order endpoints require authentication — there are no
                        // guest or anonymous order operations in this service.
                        // Fine-grained ownership checks (can this user access THIS order?)
                        // are handled by @PreAuthorize at the service layer.
                        .anyRequest().authenticated()
                )

                // Insert our JWT filter before Spring's UsernamePasswordAuthenticationFilter.
                // This ensures the SecurityContext is populated from the gateway-injected
                // X-User-Id / X-User-Role headers before any authorization decision runs.
                // Without this ordering, the authorization check runs first and always
                // rejects the request because the SecurityContext is still empty.
                .addFilterBefore(jwtAuthenticationFilter,
                        UsernamePasswordAuthenticationFilter.class)

                .build();
    }
}


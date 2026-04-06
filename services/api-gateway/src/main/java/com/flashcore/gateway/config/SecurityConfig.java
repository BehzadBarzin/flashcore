package com.flashcore.gateway.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.reactive.EnableWebFluxSecurity;
import org.springframework.security.config.web.server.ServerHttpSecurity;
import org.springframework.security.web.server.SecurityWebFilterChain;

/**
 * Minimal WebFlux security configuration for the gateway.
 *
 * The gateway does NOT use Spring Security for JWT validation —
 * that is handled by our custom JwtAuthenticationFilter (GlobalFilter).
 * Spring Security is included only to:
 *   1. Disable CSRF (stateless API, no session cookies)
 *   2. Disable HTTP Basic auth (would conflict with our Bearer token scheme)
 *   3. Allow all requests (auth decisions are in JwtAuthenticationFilter)
 *
 * Why not let Spring Security handle JWT?
 * Spring Security 6 WebFlux does support OAuth2 Resource Server with JWT,
 * but wiring it to work correctly with Spring Cloud Gateway's reactive filter
 * chain and our custom header injection requires significant boilerplate.
 * Our GlobalFilter approach is simpler, explicit, and easier to test.
 *
 * @EnableWebFluxSecurity: the reactive equivalent of @EnableWebSecurity.
 * Without this annotation, Spring Security's WebFlux auto-configuration
 * provides a default security setup that adds Basic Auth to every request —
 * which would break all API calls.
 */
@Configuration
@EnableWebFluxSecurity
public class SecurityConfig {

    @Bean
    public SecurityWebFilterChain springSecurityFilterChain(ServerHttpSecurity http) {
        return http
                .csrf(ServerHttpSecurity.CsrfSpec::disable)
                .httpBasic(ServerHttpSecurity.HttpBasicSpec::disable)
                .formLogin(ServerHttpSecurity.FormLoginSpec::disable)
                // Allow all: our JwtAuthenticationFilter handles authorization
                .authorizeExchange(auth -> auth.anyExchange().permitAll())
                .build();
    }
}
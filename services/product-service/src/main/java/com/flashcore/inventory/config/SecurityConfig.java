package com.flashcore.inventory.config;

import com.flashcore.inventory.filter.JwtAuthenticationFilter;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

@Configuration
@EnableWebSecurity
// EnableMethodSecurity activates @PreAuthorize, @PostAuthorize, @Secured.
// Without this annotation, those annotations are parsed but silently ignored.
// prePostEnabled = true is the default in Spring Security 6 when this annotation is present.
@EnableMethodSecurity
@RequiredArgsConstructor
public class SecurityConfig {

    private final JwtAuthenticationFilter jwtAuthenticationFilter;

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        return http
                // Disable CSRF: this is a stateless REST API using JWT.
                // CSRF attacks exploit the browser's cookie-based session — there are
                // no sessions here, so CSRF is not a threat vector.
                .csrf(AbstractHttpConfigurer::disable)

                // Stateless session: Spring Security will not create or use an
                // HttpSession. Each request must carry its own JWT.
                // Without this, Spring might create a session after login, and
                // the second request might succeed without a JWT — breaking
                // horizontal scaling (two requests could hit different instances).
                .sessionManagement(session ->
                        session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))

                .authorizeHttpRequests(auth -> auth
                        // Public read endpoints — no authentication required.
                        // These are aggressively cached by Redis, so even if a user is
                        // not logged in they can browse the catalog.
                        .requestMatchers(HttpMethod.GET, "/api/v1/products/**").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/v1/products/search").permitAll()
                        // Actuator health endpoint must be reachable by Kubernetes probes
                        // without any credentials.
                        .requestMatchers("/actuator/health", "/actuator/info").permitAll()
                        // All mutations require authentication; role checks are done
                        // at the method level with @PreAuthorize for finer control.
                        .anyRequest().authenticated()
                )

                // Insert our JWT filter before Spring's default username/password
                // filter. This ensures the SecurityContext is populated with the
                // JWT principal before any authorization decision is made.
                .addFilterBefore(jwtAuthenticationFilter,
                        UsernamePasswordAuthenticationFilter.class)

                .build();
    }
}
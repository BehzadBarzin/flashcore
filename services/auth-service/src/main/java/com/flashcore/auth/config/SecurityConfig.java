package com.flashcore.auth.config;

import com.flashcore.auth.filter.JwtAuthenticationFilter;
import com.flashcore.auth.service.UserDetailsServiceImpl;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.authentication.dao.DaoAuthenticationProvider;
import org.springframework.security.config.annotation.authentication.configuration.AuthenticationConfiguration;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

/**
 * Configures the Spring Security filter chain for auth-service.
 *
 * Key decisions:
 *
 * CSRF disabled: CSRF attacks require the victim to have a session cookie.
 * Our stateless JWT-based API has no session cookies — CSRF is not a threat.
 * Leaving CSRF enabled would require every POST request to include a CSRF token,
 * breaking all API clients.
 *
 * STATELESS session: Spring Security must not create HttpSessions.
 * Sessions require sticky load balancing or a distributed session store.
 * JWTs ARE the session — they carry all state the server needs.
 * SessionCreationPolicy.STATELESS ensures no JSESSIONID cookie is ever set.
 *
 * @EnableMethodSecurity: enables @PreAuthorize and @PostAuthorize on controller methods.
 * Without this annotation, @PreAuthorize annotations are parsed but never evaluated —
 * all method security checks silently pass, which is a critical security hole.
 */
@Configuration
@EnableWebSecurity
@EnableMethodSecurity
@RequiredArgsConstructor
public class SecurityConfig {

    private final JwtAuthenticationFilter jwtAuthenticationFilter;
    private final UserDetailsServiceImpl userDetailsService;

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        http
                // Disable CSRF: stateless JWT APIs are not vulnerable to CSRF
                .csrf(AbstractHttpConfigurer::disable)

                // Disable default form login and HTTP Basic — we use JWT only
                .formLogin(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)

                // Authorization rules
                .authorizeHttpRequests(auth -> auth
                        // Public endpoints — no token required
                        .requestMatchers(
                                "/auth/login",
                                "/auth/register",
                                "/auth/refresh",
                                "/actuator/health",
                                "/actuator/info"
                        ).permitAll()
                        // Prometheus metrics — only accessible from within the cluster
                        // (enforced by network policy in Kubernetes; here we require auth)
                        .requestMatchers("/actuator/prometheus").hasRole("ADMIN")
                        // All other endpoints require a valid JWT
                        .anyRequest().authenticated()
                )

                // Stateless: no sessions, no cookies
                .sessionManagement(session ->
                        session.sessionCreationPolicy(SessionCreationPolicy.STATELESS)
                )

                // Use our DaoAuthenticationProvider (not the default one)
                .authenticationProvider(authenticationProvider())

                // Insert JWT filter BEFORE Spring's UsernamePasswordAuthenticationFilter.
                // If inserted AFTER, Spring Security may reject the request before our
                // filter even runs, returning 403 for all authenticated endpoints.
                .addFilterBefore(jwtAuthenticationFilter,
                        UsernamePasswordAuthenticationFilter.class);

        return http.build();
    }

    /**
     * DaoAuthenticationProvider connects UserDetailsService to PasswordEncoder.
     * When AuthenticationManager.authenticate() is called with a
     * UsernamePasswordAuthenticationToken, this provider:
     *   1. Calls UserDetailsService.loadUserByUsername(username)
     *   2. Calls PasswordEncoder.matches(rawPassword, storedHash)
     *   3. If both succeed, returns an authenticated Authentication object
     *
     * Why set the PasswordEncoder here AND use it in AuthService?
     * The provider uses it to verify during login (compare raw vs hash).
     * AuthService uses it to hash during registration (hash raw password).
     * Both must use the same encoder instance so the hash format is compatible.
     */
    @Bean
    public AuthenticationProvider authenticationProvider() {
        DaoAuthenticationProvider provider = new DaoAuthenticationProvider(
                passwordEncoder()
        );
        provider.setUserDetailsService(userDetailsService);
        return provider;
    }

    /**
     * BCrypt with strength=12: 2^12 = 4096 iterations.
     * Benchmark on a modern CPU: ~250ms per hash.
     * This means an attacker with stolen hashes can try ~4 passwords/second per CPU core.
     * For comparison, MD5 allows ~10 billion attempts/second on a GPU.
     * 250ms is imperceptible to a human user logging in.
     * In production, consider Argon2id (argon2-jvm library) which is memory-hard
     * and considered more resistant to GPU attacks than BCrypt.
     */
    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder(12);
    }

    /**
     * AuthenticationManager is the entry point for programmatic authentication.
     * We inject it into AuthService to authenticate login requests.
     * AuthenticationConfiguration.getAuthenticationManager() returns the global
     * AuthenticationManager wired with all registered AuthenticationProviders.
     */
    @Bean
    public AuthenticationManager authenticationManager(
            AuthenticationConfiguration config) throws Exception {
        return config.getAuthenticationManager();
    }
}
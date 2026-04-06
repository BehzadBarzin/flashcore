package com.flashcore.auth.filter;

import com.flashcore.auth.service.JwtService;
import com.flashcore.auth.service.UserDetailsServiceImpl;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.lang.NonNull;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * Intercepts every HTTP request, extracts the JWT from the Authorization header,
 * validates it, and sets the Spring SecurityContext if valid.
 *
 * This filter runs WITHIN auth-service itself — it authenticates requests to
 * auth-service's own protected endpoints (e.g., POST /auth/logout, GET /auth/me).
 * The public endpoints (login, register, refresh) are excluded via SecurityConfig.
 *
 * The filter does NOT issue tokens or communicate with external services.
 * It is a pure read-and-validate operation.
 *
 * Note: In auth-service, this filter is less critical than in other services
 * (most auth-service endpoints are public) but it establishes the pattern
 * that all services use for JWT validation.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    private final JwtService jwtService;
    private final UserDetailsServiceImpl userDetailsService;

    @Override
    protected void doFilterInternal(
            @NonNull HttpServletRequest request,
            @NonNull HttpServletResponse response,
            @NonNull FilterChain filterChain) throws ServletException, IOException {

        final String authHeader = request.getHeader("Authorization");

        // Fast exit: if there's no Bearer token, pass the request through.
        // The AuthorizationFilter downstream will reject it if the endpoint requires auth.
        // We do NOT set an error response here — that is the AuthorizationFilter's job.
        if (authHeader == null || !authHeader.startsWith("Bearer ")) {
            filterChain.doFilter(request, response);
            return;
        }

        final String jwt = authHeader.substring(7); // Remove "Bearer " prefix

        try {
            final String username = jwtService.extractUsername(jwt);

            // Only authenticate if not already authenticated.
            // SecurityContextHolder may have been populated by an earlier filter in the chain.
            // Re-authenticating when already authenticated wastes a UserDetailsService call.
            if (username != null
                    && SecurityContextHolder.getContext().getAuthentication() == null) {

                UserDetails userDetails = userDetailsService.loadUserByUsername(username);

                if (jwtService.isAccessTokenValid(jwt, userDetails)) {
                    // Build the authentication token with the user's granted authorities.
                    // The second argument (credentials) is null because we don't need
                    // the raw credentials after authentication — the JWT IS the credential.
                    UsernamePasswordAuthenticationToken authToken =
                            new UsernamePasswordAuthenticationToken(
                                    userDetails,
                                    null,
                                    userDetails.getAuthorities()
                            );

                    // WebAuthenticationDetailsSource adds IP address and session ID to
                    // the authentication details. Used in audit logs and intrusion detection.
                    authToken.setDetails(
                            new WebAuthenticationDetailsSource().buildDetails(request)
                    );

                    // Store in SecurityContextHolder.
                    // SecurityContextHolder uses ThreadLocal internally, so this authentication
                    // is visible to all code on THIS thread (controller, service, etc.).
                    // It is cleared at the end of the request by SecurityContextPersistenceFilter.
                    SecurityContextHolder.getContext().setAuthentication(authToken);

                    log.debug("Authenticated user: {} for request: {}",
                            username, request.getRequestURI());
                }
            }
        } catch (Exception e) {
            // Catch all JWT exceptions (expired, malformed, invalid signature).
            // Do NOT set a response here — simply log and continue the filter chain.
            // The AuthorizationFilter will reject the now-unauthenticated request with 401.
            // If we set the response here, we'd bypass exception handlers and produce
            // inconsistent error response formats.
            log.warn("JWT processing failed for request {}: {}",
                    request.getRequestURI(), e.getMessage());
            // Clear any partial authentication state
            SecurityContextHolder.clearContext();
        }

        filterChain.doFilter(request, response);
    }

    /**
     * Excludes public endpoints from JWT processing entirely.
     * Without this, every login/register request would trigger a JWT validation
     * attempt on a request that obviously has no JWT.
     * shouldNotFilter() returning true means: skip doFilterInternal() completely,
     * pass directly to next filter.
     */
    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getServletPath();
        return path.startsWith("/auth/login")
                || path.startsWith("/auth/register")
                || path.startsWith("/auth/refresh")
                || path.startsWith("/actuator");
    }
}
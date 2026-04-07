package com.flashcore.inventory.filter;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.filter.OncePerRequestFilter;

import javax.crypto.SecretKey;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

// OncePerRequestFilter guarantees exactly one execution per HTTP request,
// even when Spring's DispatcherServlet internally forwards the request
// (e.g. for error handling). Without this guarantee, the filter could
// execute twice, double-setting the SecurityContext and causing subtle bugs.
@Slf4j
@Component
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    // The secret is injected from Vault at startup via Spring Cloud Vault.
    // It is identical to the secret in auth-service — both services share
    // the same signing key from Vault path secret/shared/jwt#secret.
    @Value("${app.jwt.secret}")
    private String jwtSecret;

    private static final String BEARER_PREFIX = "Bearer ";
    private static final String HEADER_USER_ID   = "X-User-Id";
    private static final String HEADER_USER_ROLE = "X-User-Role";

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain)
            throws ServletException, IOException {

        // Attempt 1: extract JWT from Authorization header.
        // This path is used when the request arrives directly (not via Gateway).
        String jwt = extractJwtFromHeader(request);

        if (jwt != null) {
            processJwt(jwt, request);
        } else {
            // Attempt 2: the API Gateway validated the JWT and injected these
            // headers. We still verify by checking the JWT in the header exists,
            // but if the gateway is trusted (internal network) and the JWT was
            // stripped before forwarding, we fall back to trusting the headers.
            //
            // PRODUCTION NOTE: In a real zero-trust setup, always require the
            // JWT even from the gateway — strip-and-trust is only acceptable
            // behind a private VPC with network-level controls.
            String userId   = request.getHeader(HEADER_USER_ID);
            String userRole = request.getHeader(HEADER_USER_ROLE);

            if (StringUtils.hasText(userId) && StringUtils.hasText(userRole)) {
                populateSecurityContextFromHeaders(userId, userRole, request);
            }
        }

        // Always populate MDC so every log line in this request includes userId.
        // MDC (Mapped Diagnostic Context) is a ThreadLocal map that Logback
        // includes in log patterns automatically — no need to pass userId to every method.
        String currentUserId = extractCurrentUserId();
        if (currentUserId != null) {
            MDC.put("userId", currentUserId);
        }

        try {
            filterChain.doFilter(request, response);
        } finally {
            // CRITICAL: clear MDC after the request completes.
            // MDC uses ThreadLocal, which in a thread pool (Tomcat) means the
            // thread is reused for the next request. Without clearing, the next
            // request on this thread would log the previous request's userId.
            MDC.remove("userId");
        }
    }

    private String extractJwtFromHeader(HttpServletRequest request) {
        String authHeader = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (StringUtils.hasText(authHeader) && authHeader.startsWith(BEARER_PREFIX)) {
            return authHeader.substring(BEARER_PREFIX.length());
        }
        return null;
    }

    private void processJwt(String jwt, HttpServletRequest request) {
        try {
            SecretKey key = Keys.hmacShaKeyFor(jwtSecret.getBytes(StandardCharsets.UTF_8));

            Claims claims = Jwts.parser()
                    .verifyWith(key)
                    .build()
                    .parseSignedClaims(jwt)
                    .getPayload();

            String userId = claims.getSubject();
            String role   = claims.get("role", String.class);

            if (userId != null && SecurityContextHolder.getContext().getAuthentication() == null) {
                populateSecurityContextFromHeaders(userId, role, request);
            }

        } catch (ExpiredJwtException ex) {
            // Expired tokens are not an error — they are the normal lifecycle.
            // Log at DEBUG, not WARN, to avoid alert fatigue.
            log.debug("JWT expired for request {}: {}", request.getRequestURI(), ex.getMessage());
        } catch (JwtException ex) {
            // Invalid signature, malformed token — potential attack.
            log.warn("Invalid JWT for request {}: {}", request.getRequestURI(), ex.getMessage());
        }
    }

    private void populateSecurityContextFromHeaders(String userId,
                                                    String role,
                                                    HttpServletRequest request) {
        List<SimpleGrantedAuthority> authorities = List.of(
                new SimpleGrantedAuthority("ROLE_" + role)
        );

        // We use userId (not username) as the principal because downstream
        // code needs the ID for DB lookups — converting back from username
        // would be an extra query.
        UsernamePasswordAuthenticationToken authentication =
                new UsernamePasswordAuthenticationToken(userId, null, authorities);

        authentication.setDetails(
                new WebAuthenticationDetailsSource().buildDetails(request)
        );

        SecurityContextHolder.getContext().setAuthentication(authentication);
    }

    private String extractCurrentUserId() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.isAuthenticated() && auth.getPrincipal() instanceof String) {
            return (String) auth.getPrincipal();
        }
        return null;
    }
}
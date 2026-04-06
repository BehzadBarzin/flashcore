package com.flashcore.auth.unit;

import com.flashcore.auth.filter.JwtAuthenticationFilter;
import com.flashcore.auth.service.JwtService;
import com.flashcore.auth.service.UserDetailsServiceImpl;
import jakarta.servlet.FilterChain;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class JwtAuthenticationFilterTest {

    @Mock private JwtService jwtService;
    @Mock private UserDetailsServiceImpl userDetailsService;
    @Mock private HttpServletRequest request;
    @Mock private HttpServletResponse response;
    @Mock private FilterChain filterChain;

    @InjectMocks
    private JwtAuthenticationFilter filter;

    private UserDetails testUserDetails;

    @BeforeEach
    void setUp() {
        // Clear SecurityContext between tests — shared ThreadLocal state
        SecurityContextHolder.clearContext();
        testUserDetails = new User(
                "user@example.com", "hash",
                List.of(new SimpleGrantedAuthority("ROLE_USER")));
    }

    @Test
    @DisplayName("Should authenticate and set SecurityContext for valid token")
    void doFilterInternal_validToken_setsSecurityContext() throws Exception {
        when(request.getHeader("Authorization")).thenReturn("Bearer valid.jwt.token");
        when(request.getServletPath()).thenReturn("/api/orders");
        when(jwtService.extractUsername("valid.jwt.token")).thenReturn("user@example.com");
        when(userDetailsService.loadUserByUsername("user@example.com"))
                .thenReturn(testUserDetails);
        when(jwtService.isAccessTokenValid("valid.jwt.token", testUserDetails))
                .thenReturn(true);

        filter.doFilter(request, response, filterChain);

        // SecurityContext must be populated after a valid token
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNotNull();
        assertThat(SecurityContextHolder.getContext().getAuthentication().getName())
                .isEqualTo("user@example.com");

        // Filter chain must continue — the filter does not short-circuit on success
        verify(filterChain).doFilter(request, response);
    }

    @Test
    @DisplayName("Should NOT set SecurityContext for missing Authorization header")
    void doFilterInternal_noHeader_doesNotAuthenticate() throws Exception {
        when(request.getHeader("Authorization")).thenReturn(null);
        when(request.getServletPath()).thenReturn("/api/orders");

        filter.doFilter(request, response, filterChain);

        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
        // Filter chain still continues — the filter is passive (does not reject)
        verify(filterChain).doFilter(request, response);
        // UserDetailsService must not be called when there is no token
        verifyNoInteractions(userDetailsService);
    }

    @Test
    @DisplayName("Should NOT set SecurityContext for invalid/expired token")
    void doFilterInternal_invalidToken_doesNotAuthenticate() throws Exception {
        when(request.getHeader("Authorization")).thenReturn("Bearer expired.jwt.token");
        when(request.getServletPath()).thenReturn("/api/orders");
        when(jwtService.extractUsername("expired.jwt.token")).thenReturn("user@example.com");
        when(userDetailsService.loadUserByUsername("user@example.com"))
                .thenReturn(testUserDetails);
        when(jwtService.isAccessTokenValid("expired.jwt.token", testUserDetails))
                .thenReturn(false);

        filter.doFilter(request, response, filterChain);

        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
        verify(filterChain).doFilter(request, response);
    }

    @Test
    @DisplayName("Should clear SecurityContext and continue chain on JwtException")
    void doFilterInternal_malformedToken_clearsContextAndContinues() throws Exception {
        when(request.getHeader("Authorization")).thenReturn("Bearer malformed-token");
        when(request.getServletPath()).thenReturn("/api/orders");
        // Simulate JwtService throwing on malformed token
        when(jwtService.extractUsername("malformed-token"))
                .thenThrow(new io.jsonwebtoken.MalformedJwtException("Bad token"));

        filter.doFilter(request, response, filterChain);

        // Context must be cleared (not left with partial state)
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
        // Chain must continue — exception handling is AuthorizationFilter's responsibility
        verify(filterChain).doFilter(request, response);
    }

    @Test
    @DisplayName("shouldNotFilter returns true for /auth/login — filter body is skipped")
    void shouldNotFilter_loginPath_filterIsSkipped() throws Exception {
        when(request.getServletPath()).thenReturn("/auth/login");

        filter.doFilter(request, response, filterChain);

        // Filter chain must still continue (OncePerRequestFilter handles this)
        verify(filterChain).doFilter(request, response);
        // The filter body (doFilterInternal) must NOT have executed — no header read
        verify(request, never()).getHeader("Authorization");
        verifyNoInteractions(jwtService, userDetailsService);
    }

    @Test
    @DisplayName("shouldNotFilter returns false for /api/orders — filter body executes")
    void shouldNotFilter_apiPath_filterBodyExecutes() throws Exception {
        when(request.getServletPath()).thenReturn("/api/orders");
        when(request.getHeader("Authorization")).thenReturn(null);

        filter.doFilter(request, response, filterChain);

        // Filter body ran — it attempted to read the Authorization header
        verify(request).getHeader("Authorization");
        verify(filterChain).doFilter(request, response);
    }
}
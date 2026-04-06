package com.flashcore.auth.unit;

import com.flashcore.auth.service.JwtService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;

import java.util.List;

import static org.assertj.core.api.Assertions.*;

class JwtServiceTest {

    private JwtService jwtService;
    private UserDetails testUser;

    // Keys must be >= 32 bytes for HS256 — 64 chars here = 512 bits
    private static final String TEST_SECRET =
            "test-secret-key-that-is-exactly-64-characters-long-for-hs256!!";
    private static final String TEST_REFRESH_SECRET =
            "test-refresh-key-that-is-exactly-64-characters-long-for-hs256!";

    @BeforeEach
    void setUp() {
        jwtService = new JwtService(
                TEST_SECRET, TEST_REFRESH_SECRET,
                900_000L,    // 15 min access token
                604_800_000L // 7 day refresh token
        );
        testUser = new User(
                "test@example.com",
                "hashedPassword",
                List.of(new SimpleGrantedAuthority("ROLE_USER"))
        );
    }

    @Test
    @DisplayName("Should generate a valid access token with correct claims")
    void shouldGenerateValidAccessToken() {
        String token = jwtService.generateAccessToken(testUser, 42L, "USER");

        assertThat(token).isNotBlank();
        assertThat(jwtService.extractUsername(token)).isEqualTo("test@example.com");
        assertThat(jwtService.extractUserId(token)).isEqualTo(42L);
        assertThat(jwtService.extractRole(token)).isEqualTo("USER");
    }

    @Test
    @DisplayName("Should validate a freshly generated access token")
    void shouldValidateFreshToken() {
        String token = jwtService.generateAccessToken(testUser, 42L, "USER");
        assertThat(jwtService.isAccessTokenValid(token, testUser)).isTrue();
    }

    @Test
    @DisplayName("Should reject token for wrong user")
    void shouldRejectTokenForWrongUser() {
        String token = jwtService.generateAccessToken(testUser, 42L, "USER");
        UserDetails differentUser = new User("other@example.com", "pass",
                List.of(new SimpleGrantedAuthority("ROLE_USER")));
        assertThat(jwtService.isAccessTokenValid(token, differentUser)).isFalse();
    }

    @Test
    @DisplayName("Should reject expired access token")
    void shouldRejectExpiredToken() {
        // Create a service instance with 0ms TTL — token expires immediately
        JwtService expiredService = new JwtService(
                TEST_SECRET, TEST_REFRESH_SECRET, 0L, 604_800_000L);
        String token = expiredService.generateAccessToken(testUser, 42L, "USER");
        assertThat(expiredService.isAccessTokenValid(token, testUser)).isFalse();
    }

    @Test
    @DisplayName("Should reject a refresh token used as an access token")
    void shouldRejectRefreshTokenAsAccessToken() {
        // Refresh token has type=REFRESH; access token validator checks for type=ACCESS
        String refreshToken = jwtService.generateRefreshToken(testUser);
        assertThat(jwtService.isAccessTokenValid(refreshToken, testUser)).isFalse();
    }

    @Test
    @DisplayName("Should validate a freshly generated refresh token")
    void shouldValidateFreshRefreshToken() {
        String refreshToken = jwtService.generateRefreshToken(testUser);
        assertThat(jwtService.isRefreshTokenValid(refreshToken)).isTrue();
        assertThat(jwtService.extractUsernameFromRefreshToken(refreshToken))
                .isEqualTo("test@example.com");
    }

    @Test
    @DisplayName("Should reject tampered token (modified payload)")
    void shouldRejectTamperedToken() {
        String token = jwtService.generateAccessToken(testUser, 42L, "USER");
        // Modify the middle segment (payload) — invalid base64 or different content
        String[] parts = token.split("\\\\.");
        String tamperedPayload = parts + "TAMPERED";
        String tamperedToken = parts[0] + "." + tamperedPayload + "." + parts;
        assertThat(jwtService.isAccessTokenValid(tamperedToken, testUser)).isFalse();
    }
}
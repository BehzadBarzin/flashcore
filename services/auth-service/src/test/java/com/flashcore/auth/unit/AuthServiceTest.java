package com.flashcore.auth.unit;

import com.flashcore.auth.domain.User;
import com.flashcore.auth.dto.*;
import com.flashcore.auth.exception.InvalidTokenException;
import com.flashcore.auth.exception.UserAlreadyExistsException;
import com.flashcore.auth.repository.UserRepository;
import com.flashcore.auth.service.AuthService;
import com.flashcore.auth.service.JwtService;
import com.flashcore.auth.service.UserDetailsServiceImpl;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AuthServiceTest {

    @Mock private UserRepository userRepository;
    @Mock private PasswordEncoder passwordEncoder;
    @Mock private JwtService jwtService;
    @Mock private AuthenticationManager authenticationManager;
    @Mock private UserDetailsServiceImpl userDetailsService;

    @InjectMocks
    private AuthService authService;

    @Test
    @DisplayName("Register: should create user and return tokens on valid request")
    void register_validRequest_returnsAuthResponse() {
        RegisterRequest request = new RegisterRequest(
                "new@example.com", "newuser", "Password1@");

        when(userRepository.existsByEmail("new@example.com")).thenReturn(false);
        when(userRepository.existsByUsername("newuser")).thenReturn(false);
        when(passwordEncoder.encode("Password1@")).thenReturn("hashedpw");

        User savedUser = User.builder()
                .id(1L).email("new@example.com").username("newuser")
                .passwordHash("hashedpw").role(User.Role.USER).build();
        when(userRepository.save(any(User.class))).thenReturn(savedUser);

        UserDetails userDetails = new org.springframework.security.core.userdetails.User(
                "new@example.com", "hashedpw",
                List.of(new SimpleGrantedAuthority("ROLE_USER")));
        when(userDetailsService.loadUserByUsername("new@example.com")).thenReturn(userDetails);
        when(jwtService.generateAccessToken(any(), eq(1L), eq("USER")))
                .thenReturn("access-token");
        when(jwtService.generateRefreshToken(any())).thenReturn("refresh-token");
        when(passwordEncoder.encode("refresh-token")).thenReturn("hashed-refresh");
        when(userRepository.updateRefreshToken(eq(1L), eq("hashed-refresh"), any()))
                .thenReturn(1);

        AuthResponse response = authService.register(request);

        assertThat(response.accessToken()).isEqualTo("access-token");
        assertThat(response.refreshToken()).isEqualTo("refresh-token");
        assertThat(response.userId()).isEqualTo(1L);
        assertThat(response.role()).isEqualTo("USER");
        verify(userRepository).save(any(User.class));
    }

    @Test
    @DisplayName("Register: should throw UserAlreadyExistsException if email taken")
    void register_duplicateEmail_throwsException() {
        RegisterRequest request = new RegisterRequest(
                "taken@example.com", "newuser", "Password1@");
        when(userRepository.existsByEmail("taken@example.com")).thenReturn(true);

        assertThatThrownBy(() -> authService.register(request))
                .isInstanceOf(UserAlreadyExistsException.class)
                .hasMessageContaining("Email already registered");

        // Verify user was never saved — no unnecessary DB write
        verify(userRepository, never()).save(any());
    }

    @Test
    @DisplayName("Login: should authenticate and return tokens on valid credentials")
    void login_validCredentials_returnsAuthResponse() {
        LoginRequest request = new LoginRequest("user@example.com", "Password1@");

        // AuthenticationManager returns without throwing = authentication successful
        when(authenticationManager.authenticate(any())).thenReturn(
                new UsernamePasswordAuthenticationToken("user@example.com", null));

        User user = User.builder()
                .id(5L).email("user@example.com").username("user")
                .passwordHash("hash").role(User.Role.USER).build();
        when(userRepository.findByEmail("user@example.com")).thenReturn(Optional.of(user));

        UserDetails userDetails = new org.springframework.security.core.userdetails.User(
                "user@example.com", "hash",
                List.of(new SimpleGrantedAuthority("ROLE_USER")));
        when(userDetailsService.loadUserByUsername("user@example.com")).thenReturn(userDetails);
        when(jwtService.generateAccessToken(any(), eq(5L), eq("USER")))
                .thenReturn("new-access-token");
        when(jwtService.generateRefreshToken(any())).thenReturn("new-refresh-token");
        when(passwordEncoder.encode("new-refresh-token")).thenReturn("hashed-new-refresh");
        when(userRepository.updateRefreshToken(any(), any(), any())).thenReturn(1);

        AuthResponse response = authService.login(request);

        assertThat(response.accessToken()).isEqualTo("new-access-token");
        assertThat(response.userId()).isEqualTo(5L);
    }

    @Test
    @DisplayName("Login: should throw InvalidTokenException on bad credentials")
    void login_badCredentials_throwsException() {
        LoginRequest request = new LoginRequest("user@example.com", "wrongpassword");
        when(authenticationManager.authenticate(any()))
                .thenThrow(new BadCredentialsException("Bad credentials"));

        assertThatThrownBy(() -> authService.login(request))
                .isInstanceOf(InvalidTokenException.class)
                .hasMessageContaining("Invalid email or password");
    }

    @Test
    @DisplayName("Refresh: should reject already-rotated refresh token")
    void refresh_alreadyRotatedToken_throwsException() {
        RefreshTokenRequest request = new RefreshTokenRequest("old-refresh-token");

        when(jwtService.isRefreshTokenValid("old-refresh-token")).thenReturn(true);
        when(jwtService.extractUsernameFromRefreshToken("old-refresh-token"))
                .thenReturn("user@example.com");

        User user = User.builder()
                .id(5L).email("user@example.com")
                .refreshTokenHash("hash-of-different-token")  // Different token already stored
                .refreshTokenExpiresAt(Instant.now().plusSeconds(3600))
                .build();
        when(userRepository.findByEmail("user@example.com")).thenReturn(Optional.of(user));

        // The submitted token does NOT match the stored hash
        when(passwordEncoder.matches("old-refresh-token", "hash-of-different-token"))
                .thenReturn(false);

        assertThatThrownBy(() -> authService.refresh(request))
                .isInstanceOf(InvalidTokenException.class)
                .hasMessageContaining("already been used");
    }
}
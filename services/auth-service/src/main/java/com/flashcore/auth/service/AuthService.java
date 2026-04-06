package com.flashcore.auth.service;

import com.flashcore.auth.domain.User;
import com.flashcore.auth.dto.*;
import com.flashcore.auth.exception.InvalidTokenException;
import com.flashcore.auth.exception.UserAlreadyExistsException;
import com.flashcore.auth.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

/**
 * AuthService is the business logic layer for authentication.
 * It orchestrates: UserRepository (persistence), JwtService (token generation),
 * AuthenticationManager (credential verification), and PasswordEncoder (hashing).
 *
 * Key design: this service throws domain exceptions (UserAlreadyExistsException,
 * InvalidTokenException) that the GlobalExceptionHandler maps to specific HTTP responses.
 * Controllers are kept thin — they validate input, call service, return response.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AuthService {

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final AuthenticationManager authenticationManager;
    private final UserDetailsServiceImpl userDetailsService;

    /**
     * Registers a new user.
     *
     * The duplicate check (existsByEmail + existsByUsername) before the INSERT
     * is a fast-fail UX optimization — it returns a specific error message
     * ("email already registered") rather than a generic SQL unique constraint violation.
     * However, this creates a TOCTOU (time-of-check-time-of-use) race:
     * two concurrent registrations with the same email could both pass the check
     * and then fail on the DB INSERT. The DB unique constraint is the authoritative
     * guard; the service-level check is UX sugar.
     * The GlobalExceptionHandler catches the DataIntegrityViolationException from
     * the DB constraint and returns a clean 409 Conflict response.
     */
    @Transactional
    public AuthResponse register(RegisterRequest request) {
        if (userRepository.existsByEmail(request.email())) {
            throw new UserAlreadyExistsException("Email already registered: " + request.email());
        }
        if (userRepository.existsByUsername(request.username())) {
            throw new UserAlreadyExistsException("Username taken: " + request.username());
        }

        User user = User.builder()
                .email(request.email())
                .username(request.username())
                // BCrypt: the default strength is 10 rounds (2^10 = 1024 iterations).
                // Higher rounds = harder to brute-force but slower to hash.
                // 10 rounds takes ~100ms, which is acceptable for a login endpoint
                // but would be catastrophic if called on every request.
                // BCryptPasswordEncoder is configured in SecurityConfig with strength=12
                // for a better security/performance balance on modern hardware.
                .passwordHash(passwordEncoder.encode(request.password()))
                .role(User.Role.USER)
                .build();

        User savedUser = userRepository.save(user);
        return generateAuthResponse(savedUser);
    }

    /**
     * Authenticates an existing user.
     *
     * AuthenticationManager.authenticate() calls UserDetailsService.loadUserByUsername(),
     * then PasswordEncoder.matches() to compare the submitted password with the stored hash.
     * If either fails, it throws AuthenticationException (specifically BadCredentialsException).
     *
     * We deliberately catch the generic AuthenticationException and rethrow with a generic
     * message. This prevents timing attacks: a very different response time for "user not found"
     * vs "wrong password" would let an attacker determine whether an email is registered.
     * BCrypt's constant-time comparison already mitigates this at the hash level, but
     * the consistent exception handling is an additional safeguard.
     */
    @Transactional
    public AuthResponse login(LoginRequest request) {
        try {
            authenticationManager.authenticate(
                    new UsernamePasswordAuthenticationToken(request.email(), request.password())
            );
        } catch (AuthenticationException e) {
            // Log internally with details; return generic message to client
            log.warn("Failed login attempt for email: {}", request.email());
            throw new InvalidTokenException("Invalid email or password");
        }

        User user = userRepository.findByEmail(request.email())
                .orElseThrow(() -> new InvalidTokenException("Invalid email or password"));

        return generateAuthResponse(user);
    }

    /**
     * Rotates the refresh token.
     *
     * The full flow:
     * 1. Client sends the refresh token (raw, not hashed)
     * 2. We validate JWT structure + expiry
     * 3. We hash the incoming token and compare to the stored hash
     * 4. If valid: generate new access token + new refresh token
     * 5. Store the new refresh token hash (invalidating the old one)
     * 6. Return new tokens
     *
     * Why hash the refresh token before storage?
     * If the database is compromised, hashed refresh tokens cannot be used.
     * The attacker would need to find the pre-image of BCrypt hashes — computationally
     * infeasible. For refresh tokens (random 256+ bit strings), a simple SHA-256 hash
     * (without salt) is sufficient because rainbow tables cannot exist for random tokens.
     * We use BCrypt anyway for consistency, but SHA-256 would also be acceptable here.
     */
    @Transactional
    public AuthResponse refresh(RefreshTokenRequest request) {
        String refreshToken = request.refreshToken();

        if (!jwtService.isRefreshTokenValid(refreshToken)) {
            throw new InvalidTokenException("Refresh token is invalid or expired");
        }

        String username = jwtService.extractUsernameFromRefreshToken(refreshToken);
        User user = userRepository.findByEmail(username)
                .orElseThrow(() -> new InvalidTokenException("User not found"));

        // Verify the submitted refresh token matches the stored hash.
        // This check ensures token reuse is rejected even if the JWT hasn't expired.
        if (user.getRefreshTokenHash() == null
                || !passwordEncoder.matches(refreshToken, user.getRefreshTokenHash())) {
            // Potential token theft detected: the submitted refresh token is valid
            // (passes JWT signature check) but doesn't match the stored hash.
            // This means either: (a) the token was already rotated (client out of sync),
            // or (b) a stolen token is being used after the legitimate user already rotated it.
            // In a high-security system, you would also revoke ALL sessions for this user here.
            log.warn("Refresh token reuse attempt detected for user: {}", username);
            throw new InvalidTokenException("Refresh token has already been used");
        }

        return generateAuthResponse(user);
    }

    @Transactional
    public void logout(Long userId) {
        userRepository.revokeRefreshToken(userId);
        log.info("User {} logged out — refresh token revoked", userId);
    }

    @Transactional
    public void logoutByEmail(String email) {
        User user = userRepository.findByEmail(email)
                .orElseThrow(() -> new InvalidTokenException("User not found"));
        logout(user.getId());
    }

    /**
     * Generates both tokens and stores the refresh token hash.
     * Called from register(), login(), and refresh().
     */
    private AuthResponse generateAuthResponse(User user) {
        UserDetails userDetails = userDetailsService.loadUserByUsername(user.getEmail());

        String accessToken = jwtService.generateAccessToken(
                userDetails, user.getId(), user.getRole().name());
        String refreshToken = jwtService.generateRefreshToken(userDetails);

        // Hash the refresh token before storing.
        // The client receives the raw token; the DB stores only the hash.
        String refreshTokenHash = passwordEncoder.encode(refreshToken);
        Instant refreshTokenExpiry = Instant.now().plus(7, ChronoUnit.DAYS);

        userRepository.updateRefreshToken(user.getId(), refreshTokenHash, refreshTokenExpiry);

        return new AuthResponse(
                accessToken,
                refreshToken,
                "Bearer",
                900L,  // 15 minutes in seconds
                user.getId(),
                user.getUsername(),
                user.getRole().name()
        );
    }
}
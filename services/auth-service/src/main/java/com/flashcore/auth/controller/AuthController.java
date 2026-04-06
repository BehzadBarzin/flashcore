package com.flashcore.auth.controller;

import com.flashcore.auth.dto.*;
import com.flashcore.auth.service.AuthService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.web.bind.annotation.*;

/**
 * Auth controller: thin layer between HTTP and AuthService.
 *
 * Why @RequestBody with @Valid?
 * @Valid triggers Jakarta Bean Validation (JSR-380) on the DTO.
 * Validation errors throw MethodArgumentNotValidException, caught by GlobalExceptionHandler
 * which returns a structured 400 response with field-level error messages.
 * Without @Valid, invalid input (null email, short password) passes through to the service.
 */
@Slf4j
@RestController
@RequestMapping("/auth")
@RequiredArgsConstructor
public class AuthController {

    private final AuthService authService;

    @PostMapping("/register")
    @ResponseStatus(HttpStatus.CREATED)
    public AuthResponse register(@RequestBody @Valid RegisterRequest request) {
        log.info("Registration attempt for email: {}", request.email());
        return authService.register(request);
    }

    @PostMapping("/login")
    public AuthResponse login(@RequestBody @Valid LoginRequest request) {
        // Don't log the email on login — it would appear in Loki logs
        // and could be used to profile which emails are active in the system.
        log.info("Login attempt received");
        return authService.login(request);
    }

    @PostMapping("/refresh")
    public AuthResponse refresh(@RequestBody @Valid RefreshTokenRequest request) {
        return authService.refresh(request);
    }

    /**
     * @AuthenticationPrincipal injects the UserDetails from the SecurityContext.
     * This is set by JwtAuthenticationFilter earlier in the request chain.
     * If no authentication is present (unauthenticated request), Spring Security
     * rejects the request before reaching this method (the @PreAuthorize or
     * requestMatcher().authenticated() rules fire first).
     *
     * Why not read userId from a path variable or request parameter?
     * Users should only be able to logout THEIR OWN session.
     * Reading userId from the authenticated principal (extracted from the JWT)
     * rather than from a request parameter prevents a user from logging out
     * another user's session by passing a different userId.
     */
    @PostMapping("/logout")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<Void> logout(@AuthenticationPrincipal UserDetails userDetails) {
        // Extract userId from the UserDetails — we need to look it up
        // In a real scenario, we'd extract it from the JWT claims directly
        // For now we use the email to find the user
        // A cleaner approach: create a custom Authentication object that holds userId
        log.info("Logout request from: {}", userDetails.getUsername());
        // We call logout with the username — AuthService resolves userId
        authService.logoutByEmail(userDetails.getUsername());
        // 204 No Content: the action succeeded but there is no response body.
        // 200 with an empty body would also work but 204 is semantically cleaner.
        return ResponseEntity.noContent().build();
    }
}
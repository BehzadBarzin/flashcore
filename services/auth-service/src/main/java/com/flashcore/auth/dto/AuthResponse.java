// src/main/java/com/flashcore/auth/dto/AuthResponse.java
package com.flashcore.auth.dto;

public record AuthResponse(
        String accessToken,
        String refreshToken,
        String tokenType,    // Always "Bearer" — included so clients don't hardcode it
        long expiresIn,      // Access token TTL in seconds — lets client schedule refresh
        Long userId,
        String username,
        String role
) {}
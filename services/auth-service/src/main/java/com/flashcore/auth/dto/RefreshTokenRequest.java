// src/main/java/com/flashcore/auth/dto/RefreshTokenRequest.java
package com.flashcore.auth.dto;

import jakarta.validation.constraints.NotBlank;

public record RefreshTokenRequest(
        @NotBlank(message = "Refresh token is required")
        String refreshToken
) {}
// src/main/java/com/flashcore/auth/dto/RegisterRequest.java
package com.flashcore.auth.dto;

import jakarta.validation.constraints.*;

public record RegisterRequest(
        @NotBlank @Email
        String email,

        @NotBlank @Size(min = 3, max = 50)
        String username,

        @NotBlank @Size(min = 8, max = 128)
        // Pattern enforces at least one digit, one lowercase, one uppercase, one special char.
        // This validation is also enforced on the frontend (Zod schema) — defence in depth.
        @Pattern(
                regexp = "^(?=.*[0-9])(?=.*[a-z])(?=.*[A-Z])(?=.*[@#$%^&+=!]).{8,128}$",
                message = "Password must contain uppercase, lowercase, digit, and special character"
        )
        String password
) {}
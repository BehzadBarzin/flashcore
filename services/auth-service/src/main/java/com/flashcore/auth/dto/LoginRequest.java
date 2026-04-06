// src/main/java/com/flashcore/auth/dto/LoginRequest.java
package com.flashcore.auth.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * Using records for DTOs: records are immutable by design, which is correct
 * for request objects (you never want to modify a request in-flight).
 * Lombok @Data on a class achieves the same result but is mutable by default.
 * Java records communicate intent clearly: "this is a data carrier, not a domain object."
 */
public record LoginRequest(
        @NotBlank(message = "Email is required")
        @Email(message = "Email must be valid")
        String email,

        @NotBlank(message = "Password is required")
        @Size(min = 8, message = "Password must be at least 8 characters")
        String password
) {}
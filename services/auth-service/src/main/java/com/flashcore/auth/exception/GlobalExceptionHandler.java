// src/main/java/com/flashcore/auth/exception/GlobalExceptionHandler.java
package com.flashcore.auth.exception;

import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.net.URI;
import java.time.Instant;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Centralized exception handler for auth-service.
 *
 * Why ProblemDetail (RFC 7807) instead of a custom ErrorResponse POJO?
 * ProblemDetail is a standardized HTTP error response format supported natively
 * in Spring 6+. Clients can parse errors from all Spring services using the same format.
 * It includes: type (URI), title, status, detail, instance (request URI).
 * We extend it with a "timestamp" and "errors" field for validation errors.
 *
 * Why @RestControllerAdvice instead of @ControllerAdvice?
 * @RestControllerAdvice = @ControllerAdvice + @ResponseBody.
 * Without @ResponseBody, exception handler methods return view names, not JSON.
 */
@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

    @ExceptionHandler(UserAlreadyExistsException.class)
    public ProblemDetail handleUserAlreadyExists(UserAlreadyExistsException ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, ex.getMessage());
        problem.setTitle("User Already Exists");
        problem.setType(URI.create("<https://flashcore.com/errors/user-already-exists>"));
        problem.setProperty("timestamp", Instant.now());
        return problem;
    }

    @ExceptionHandler(InvalidTokenException.class)
    public ProblemDetail handleInvalidToken(InvalidTokenException ex) {
        // Note: we log at INFO, not WARN, because invalid tokens are common
        // (expired tokens, clients with stale cached tokens) — not security events.
        log.info("Invalid token: {}", ex.getMessage());
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.UNAUTHORIZED, ex.getMessage());
        problem.setTitle("Authentication Failed");
        problem.setType(URI.create("<https://flashcore.com/errors/authentication-failed>"));
        problem.setProperty("timestamp", Instant.now());
        return problem;
    }

    /**
     * Handles @Valid validation failures.
     * Collects all field errors into a map: {fieldName: errorMessage}.
     * This gives clients enough information to display per-field error messages.
     */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ProblemDetail handleValidationErrors(MethodArgumentNotValidException ex) {
        Map<String, String> errors = ex.getBindingResult().getFieldErrors().stream()
                .collect(Collectors.toMap(
                        FieldError::getField,
                        FieldError::getDefaultMessage,
                        // If same field has multiple errors, concatenate them
                        (existing, replacement) -> existing + "; " + replacement
                ));

        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.BAD_REQUEST, "Request validation failed");
        problem.setTitle("Validation Error");
        problem.setType(URI.create("<https://flashcore.com/errors/validation-failed>"));
        problem.setProperty("timestamp", Instant.now());
        problem.setProperty("errors", errors);
        return problem;
    }

    /**
     * Catches DB-level unique constraint violations (race condition during registration).
     * The service-level check (existsByEmail) is the fast path;
     * this handler is the safety net.
     */
    @ExceptionHandler(DataIntegrityViolationException.class)
    public ProblemDetail handleDataIntegrity(DataIntegrityViolationException ex) {
        log.warn("Data integrity violation: {}", ex.getMessage());
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.CONFLICT, "A user with this email or username already exists");
        problem.setTitle("Conflict");
        problem.setType(URI.create("<https://flashcore.com/errors/conflict>"));
        problem.setProperty("timestamp", Instant.now());
        return problem;
    }

    @ExceptionHandler(Exception.class)
    public ProblemDetail handleUnexpected(Exception ex) {
        // Log with full stack trace for unexpected errors
        log.error("Unexpected error: {}", ex.getMessage(), ex);
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.INTERNAL_SERVER_ERROR, "An unexpected error occurred");
        problem.setTitle("Internal Server Error");
        problem.setType(URI.create("<https://flashcore.com/errors/internal-error>"));
        problem.setProperty("timestamp", Instant.now());
        return problem;
    }
}
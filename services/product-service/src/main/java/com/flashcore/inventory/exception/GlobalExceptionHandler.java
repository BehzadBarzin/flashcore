package com.flashcore.inventory.exception;

import jakarta.validation.ConstraintViolationException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;

import java.net.URI;
import java.time.Instant;
import java.util.Map;
import java.util.stream.Collectors;

// @RestControllerAdvice is @ControllerAdvice + @ResponseBody.
// It intercepts exceptions thrown from any @Controller or @RestController
// and maps them to HTTP responses before Spring's default error handling
// (which would return an HTML error page — useless for a REST API).
@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

    // RFC 7807 ProblemDetail provides a standardized JSON error schema:
    // { "type": "...", "title": "...", "status": 404, "detail": "...", ... }
    // Using ProblemDetail means clients don't need to know our custom error shape.

    @ExceptionHandler(ProductNotFoundException.class)
    public ResponseEntity<ProblemDetail> handleProductNotFound(
            ProductNotFoundException ex, WebRequest request) {

        log.warn("Product not found: {}", ex.getMessage());

        ProblemDetail problem = ProblemDetail
                .forStatusAndDetail(HttpStatus.NOT_FOUND, ex.getMessage());
        problem.setTitle("Product Not Found");
        problem.setType(URI.create("https://flashcore.com/errors/product-not-found"));
        problem.setProperty("timestamp", Instant.now());

        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(problem);
    }

    @ExceptionHandler(DuplicateSkuException.class)
    public ResponseEntity<ProblemDetail> handleDuplicateSku(
            DuplicateSkuException ex, WebRequest request) {

        log.warn("Duplicate SKU attempted: {}", ex.getSku());

        ProblemDetail problem = ProblemDetail
                .forStatusAndDetail(HttpStatus.CONFLICT, ex.getMessage());
        problem.setTitle("Duplicate SKU");
        problem.setType(URI.create("https://flashcore.com/errors/duplicate-sku"));
        problem.setProperty("sku", ex.getSku());
        problem.setProperty("timestamp", Instant.now());

        return ResponseEntity.status(HttpStatus.CONFLICT).body(problem);
    }

    // Bean validation failures from @Valid on request bodies.
    // Returns a map of { fieldName -> errorMessage } so the client knows
    // exactly which fields failed and why — not just "validation failed."
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ProblemDetail> handleValidationErrors(
            MethodArgumentNotValidException ex) {

        Map<String, String> fieldErrors = ex.getBindingResult()
                .getFieldErrors()
                .stream()
                .collect(Collectors.toMap(
                        FieldError::getField,
                        fieldError -> fieldError.getDefaultMessage() != null
                                ? fieldError.getDefaultMessage()
                                : "Invalid value",
                        // If the same field has multiple violations, concatenate them.
                        (existing, replacement) -> existing + "; " + replacement
                ));

        ProblemDetail problem = ProblemDetail
                .forStatusAndDetail(HttpStatus.BAD_REQUEST, "Validation failed");
        problem.setTitle("Validation Error");
        problem.setType(URI.create("https://flashcore.com/errors/validation"));
        problem.setProperty("fieldErrors", fieldErrors);
        problem.setProperty("timestamp", Instant.now());

        return ResponseEntity.badRequest().body(problem);
    }

    // @RequestParam and @PathVariable validation failures.
    @ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<ProblemDetail> handleConstraintViolation(
            ConstraintViolationException ex) {

        ProblemDetail problem = ProblemDetail
                .forStatusAndDetail(HttpStatus.BAD_REQUEST, ex.getMessage());
        problem.setTitle("Constraint Violation");
        problem.setType(URI.create("https://flashcore.com/errors/constraint-violation"));
        problem.setProperty("timestamp", Instant.now());

        return ResponseEntity.badRequest().body(problem);
    }

    // Concurrent modification: two admins updated the same product simultaneously.
    // Hibernate increments the @Version field on save; if the version in the DB
    // doesn't match what the caller read, this exception is thrown.
    // Returning 409 Conflict tells the client: "re-fetch and retry."
    @ExceptionHandler(ObjectOptimisticLockingFailureException.class)
    public ResponseEntity<ProblemDetail> handleOptimisticLock(
            ObjectOptimisticLockingFailureException ex) {

        log.warn("Optimistic lock conflict on product update: {}", ex.getMessage());

        ProblemDetail problem = ProblemDetail
                .forStatusAndDetail(HttpStatus.CONFLICT,
                        "Product was modified by another request. Please fetch the latest version and retry.");
        problem.setTitle("Concurrent Modification");
        problem.setType(URI.create("https://flashcore.com/errors/concurrent-modification"));
        problem.setProperty("timestamp", Instant.now());

        return ResponseEntity.status(HttpStatus.CONFLICT).body(problem);
    }

    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<ProblemDetail> handleAccessDenied(AccessDeniedException ex) {
        ProblemDetail problem = ProblemDetail
                .forStatusAndDetail(HttpStatus.FORBIDDEN, "Insufficient permissions");
        problem.setTitle("Access Denied");
        problem.setType(URI.create("https://flashcore.com/errors/forbidden"));
        problem.setProperty("timestamp", Instant.now());
        return ResponseEntity.status(HttpStatus.FORBIDDEN).body(problem);
    }

    // Catch-all: prevents stack traces leaking to clients.
    // Log at ERROR so the OTel trace gets flagged as a failed span.
    @ExceptionHandler(Exception.class)
    public ResponseEntity<ProblemDetail> handleUnexpected(Exception ex,
                                                          WebRequest request) {
        log.error("Unexpected error processing request {}: {}",
                request.getDescription(false), ex.getMessage(), ex);

        ProblemDetail problem = ProblemDetail
                .forStatusAndDetail(HttpStatus.INTERNAL_SERVER_ERROR,
                        "An unexpected error occurred. Please contact support.");
        problem.setTitle("Internal Server Error");
        problem.setType(URI.create("https://flashcore.com/errors/internal"));
        problem.setProperty("timestamp", Instant.now());

        return ResponseEntity.internalServerError().body(problem);
    }
}
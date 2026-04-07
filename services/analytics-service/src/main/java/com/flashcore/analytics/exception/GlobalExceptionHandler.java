// exception/GlobalExceptionHandler.java
package com.flashcore.analytics.exception;

import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.net.URI;
import java.time.Instant;

@RestControllerAdvice
@Slf4j
public class GlobalExceptionHandler {

    // ProblemDetail is RFC 7807 — a standardized JSON error body.
    // It replaces ad-hoc {"error": "...", "message": "..."} responses
    // with a structured format that API clients can depend on.
    // Structure: { type, title, status, detail, instance, + custom properties }
    @ExceptionHandler(AnalyticsException.class)
    public ProblemDetail handleAnalyticsException(AnalyticsException ex) {
        log.error("Analytics service error: {}", ex.getMessage(), ex);
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.INTERNAL_SERVER_ERROR, ex.getMessage()
        );
        problem.setType(URI.create("<https://flashcore.io/errors/analytics-error>"));
        problem.setTitle("Analytics Service Error");
        problem.setProperty("timestamp", Instant.now());
        return problem;
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ProblemDetail handleIllegalArgument(IllegalArgumentException ex) {
        log.warn("Invalid argument: {}", ex.getMessage());
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.BAD_REQUEST, ex.getMessage()
        );
        problem.setType(URI.create("<https://flashcore.io/errors/invalid-argument>"));
        problem.setTitle("Invalid Argument");
        problem.setProperty("timestamp", Instant.now());
        return problem;
    }
}
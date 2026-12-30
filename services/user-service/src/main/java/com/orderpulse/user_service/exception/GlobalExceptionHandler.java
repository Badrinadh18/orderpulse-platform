package com.orderpulse.user_service.exception;


import io.jsonwebtoken.JwtException;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.*;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.validation.FieldError;
import com.orderpulse.common.exception.ResourceNotFoundException;
import com.orderpulse.common.exception.DuplicateResourceException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Centralized exception handler for {@code user-service} using Spring's built-in
 * RFC 9457 / RFC 7807 {@link ProblemDetail} format.
 *
 * <p>Keeps controllers clean (no try/catch boilerplate) and guarantees that:
 * <ul>
 *   <li>Every error returns a consistent JSON structure with {@code status}, {@code title},
 *       {@code detail}, {@code errorCode}, and {@code timestamp}.</li>
 *   <li>Internal stack traces and database details are never leaked to API clients.</li>
 * </ul>
 */
@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

    // ── Domain Exceptions ─────────────────────────────────────────────────────

    /**
     * Handles duplicate email, username, or phone number during registration/update.
     */
    @ExceptionHandler(DuplicateResourceException.class)
    public ProblemDetail handleDuplicateResource(DuplicateResourceException ex) {
        log.warn("Conflict error: {}", ex.getMessage());
        return buildProblem(HttpStatus.CONFLICT, "Duplicate Resource", ex.getMessage(), "DUPLICATE_RESOURCE");
    }

    /**
     * Handles missing user lookups by ID, email, phone, or username.
     */
    @ExceptionHandler(ResourceNotFoundException.class)
    public ProblemDetail handleResourceNotFound(ResourceNotFoundException ex) {
        log.warn("Resource not found: {}", ex.getMessage());
        return buildProblem(HttpStatus.NOT_FOUND, "Resource Not Found", ex.getMessage(), "RESOURCE_NOT_FOUND");
    }

    // ── Validation & Bad Input ────────────────────────────────────────────────

    /**
     * Handles Jakarta Bean Validation ({@code @Valid}) failures on request DTOs.
     * Collects every invalid field into an {@code errors} map so the client can display
     * all validation issues in a single round-trip.
     */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ProblemDetail handleValidationErrors(MethodArgumentNotValidException ex) {
        Map<String, String> fieldErrors = new HashMap<>();
        for (FieldError error : ex.getBindingResult().getFieldErrors()) {
            fieldErrors.put(error.getField(), error.getDefaultMessage());
        }

        log.debug("Validation failed on {} field(s): {}", fieldErrors.size(), fieldErrors.keySet());

        ProblemDetail problem = buildProblem(
                HttpStatus.BAD_REQUEST,
                "Validation Failed",
                "One or more request fields are invalid.",
                "VALIDATION_FAILED"
        );
        problem.setProperty("errors", fieldErrors);
        return problem;
    }

    /**
     * Handles invalid arguments such as malformed Authorization headers or invalid refresh tokens.
     */
    @ExceptionHandler(IllegalArgumentException.class)
    public ProblemDetail handleIllegalArgument(IllegalArgumentException ex) {
        log.warn("Bad request: {}", ex.getMessage());
        return buildProblem(HttpStatus.BAD_REQUEST, "Bad Request", ex.getMessage(), "BAD_REQUEST");
    }

    // ── Security Exceptions ───────────────────────────────────────────────────

    /**
     * Handles failed logins. Returns a generic message to avoid revealing
     * whether the account exists or only the password was wrong.
     */
    @ExceptionHandler(BadCredentialsException.class)
    public ProblemDetail handleBadCredentials(BadCredentialsException ex) {
        log.warn("Authentication failed: invalid credentials");
        return buildProblem(
                HttpStatus.UNAUTHORIZED,
                "Unauthorized",
                "Invalid identifier or password.",
                "INVALID_CREDENTIALS"
        );
    }
    /**
     * Handles path/query parameter conversion errors (e.g., malformed UUID or numeric param).
     */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ProblemDetail handleTypeMismatch(MethodArgumentTypeMismatchException ex) {
        String detail = "Invalid value '" + ex.getValue() + "' for parameter '" + ex.getName() + "'.";
        log.warn("Invalid parameter '{}': value='{}'", ex.getName(), ex.getValue());

        ProblemDetail problem = buildProblem(
                HttpStatus.BAD_REQUEST,
                "Invalid Parameter",
                detail,
                "INVALID_PARAMETER"
        );
        problem.setProperty("errors", Map.of(ex.getName(), detail));
        return problem;
    }

    /**
     * Handles {@code @PreAuthorize} role/ownership failures (e.g., ROLE_USER calling ADMIN endpoint).
     */
    @ExceptionHandler(AccessDeniedException.class)
    public ProblemDetail handleAccessDenied(AccessDeniedException ex) {
        log.warn("Access denied: {}", ex.getMessage());
        return buildProblem(
                HttpStatus.FORBIDDEN,
                "Forbidden",
                "You do not have permission to perform this action.",
                "ACCESS_DENIED"
        );
    }
    // Handles malformed JSON, bad number/decimal syntax, or invalid enum values in request body
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ProblemDetail handleUnreadableMessage(HttpMessageNotReadableException ex) {
        log.warn("Malformed request body : {}", ex.getMessage());
        return buildProblem(HttpStatus.BAD_REQUEST, "Malformed Request Body",
                "Request body is missing, malformed, or contains an invalid value type.",
                "MALFORMED_REQUEST");
    }

    /**
     * Handles missing required HTTP headers (e.g., missing Authorization header on /refresh or /logout).
     */
    @ExceptionHandler(org.springframework.web.bind.MissingRequestHeaderException.class)
    public ProblemDetail handleMissingRequestHeader(
            org.springframework.web.bind.MissingRequestHeaderException ex) {
        log.warn("Missing required header: {}", ex.getHeaderName());
        return buildProblem(
                HttpStatus.BAD_REQUEST,
                "Missing Header",
                "Required header '" + ex.getHeaderName() + "' is missing.",
                "MISSING_HEADER"
        );
    }

    @ExceptionHandler(JwtException.class)
    public ProblemDetail handleJwtException(JwtException ex) {
        log.warn("Invalid JWT: {}", ex.getMessage());
        return buildProblem(
                HttpStatus.UNAUTHORIZED,
                "Invalid Token",
                "The provided token is invalid or expired.",
                "INVALID_TOKEN"
        );
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ProblemDetail> handleMethodNotSupported(
            HttpRequestMethodNotSupportedException ex) {
        String supported = ex.getSupportedHttpMethods() == null
                ? ""
                : ex.getSupportedHttpMethods().stream()
                .map(HttpMethod::name)
                .collect(Collectors.joining(", "));
        log.warn("Method not allowed: {} (supported: {})", ex.getMethod(), supported);

        ProblemDetail problem = buildProblem(
                HttpStatus.METHOD_NOT_ALLOWED,
                "Method Not Allowed",
                "HTTP method '" + ex.getMethod() + "' is not supported for this endpoint."
                        + (supported.isEmpty() ? "" : " Supported methods: " + supported),
                "METHOD_NOT_ALLOWED"
        );

        HttpHeaders headers = new HttpHeaders();
        if (ex.getSupportedHttpMethods() != null) {
            headers.setAllow(ex.getSupportedHttpMethods());
        }

        return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED)
                .headers(headers)
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(problem);
    }
    // ── Catch-All Fallback ────────────────────────────────────────────────────

    /**
     * Catches any unexpected server error. Logs the full stack trace server-side
     * while returning a safe, generic message to the client.
     */
    @ExceptionHandler(Exception.class)
    public ProblemDetail handleUnexpectedException(Exception ex) {
        log.error("Unhandled exception occurred", ex);
        return buildProblem(
                HttpStatus.INTERNAL_SERVER_ERROR,
                "Internal Server Error",
                "An unexpected error occurred. Please try again later.",
                "INTERNAL_ERROR"
        );
    }

    // ── Helper ────────────────────────────────────────────────────────────────

    private ProblemDetail buildProblem(HttpStatus status,
                                       String title,
                                       String detail,
                                       String errorCode) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setTitle(title);
        problem.setProperty("errorCode", errorCode);
        problem.setProperty("timestamp", Instant.now());
        return problem;
    }
}
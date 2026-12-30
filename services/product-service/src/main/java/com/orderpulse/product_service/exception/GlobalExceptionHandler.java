package com.orderpulse.product_service.exception;

import com.orderpulse.common.exception.DuplicateResourceException;
import com.orderpulse.common.exception.ResourceNotFoundException;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.validation.FieldError;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.net.URI;
import java.sql.SQLException;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Centralized RFC 9457 {@link ProblemDetail} exception handler for {@code product-service}.
 *
 * <p>Consumes shared pure-Java exceptions from {@code common-lib} alongside local
 * domain exceptions, translates PostgreSQL constraint races safely via ANSI SQLState
 * codes, maps {@code @PreAuthorize} denials to {@code 403 Forbidden}, and prevents
 * framework/HTTP errors from falling into a misleading {@code 500}.
 *
 * <p>Note: filter-chain auth failures (missing/expired/blacklisted JWTs) happen before
 * {@code DispatcherServlet} and are returned in the same {@code ProblemDetail} format
 * by {@code SecurityConfig}'s {@code AuthenticationEntryPoint} / {@code AccessDeniedHandler}.
 */
@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

    // ── Shared & Local Domain Exceptions ──────────────────────────────────────

    // Maps missing/soft-deleted Category or Product lookups from common-lib to 404
    @ExceptionHandler(ResourceNotFoundException.class)
    public ProblemDetail handleResourceNotFound(ResourceNotFoundException ex,
                                                HttpServletRequest request) {
        log.warn("Resource not found: {} [path={}]", ex.getMessage(), request.getRequestURI());
        return buildProblem(HttpStatus.NOT_FOUND, "Resource Not Found",
                ex.getMessage(), "RESOURCE_NOT_FOUND", request);
    }

    // Maps duplicate SKU, category name, or slug checks from common-lib to 409
    @ExceptionHandler(DuplicateResourceException.class)
    public ProblemDetail handleDuplicateResource(DuplicateResourceException ex,
                                                 HttpServletRequest request) {
        log.warn("Duplicate resource conflict: {} [path={}]", ex.getMessage(), request.getRequestURI());
        return buildProblem(HttpStatus.CONFLICT, "Duplicate Resource",
                ex.getMessage(), "DUPLICATE_RESOURCE", request);
    }

    // Attaches structured stock shortfall fields so React/order-service never parse error text
    @ExceptionHandler(InsufficientStockException.class)
    public ProblemDetail handleInsufficientStock(InsufficientStockException ex,
                                                 HttpServletRequest request) {
        log.warn("Insufficient stock: {} [path={}]", ex.getMessage(), request.getRequestURI());
        ProblemDetail problem = buildProblem(HttpStatus.CONFLICT, "Insufficient Stock",
                ex.getMessage(), "INSUFFICIENT_STOCK", request);
        problem.setProperty("productId", ex.getProductId());
        problem.setProperty("skuCode", ex.getSkuCode());
        problem.setProperty("requestedQuantity", ex.getRequestedQuantity());
        problem.setProperty("availableQuantity", ex.getAvailableQuantity());
        return problem;
    }

    // Maps semantic state conflicts (e.g., hiding a category that still has active products)
    @ExceptionHandler(IllegalStateException.class)
    public ProblemDetail handleIllegalState(IllegalStateException ex,
                                            HttpServletRequest request) {
        log.warn("State conflict: {} [path={}]", ex.getMessage(), request.getRequestURI());
        return buildProblem(HttpStatus.CONFLICT, "Resource Conflict",
                ex.getMessage(), "RESOURCE_CONFLICT", request);
    }

    // Maps invalid service-level arguments (e.g., minPrice > maxPrice, invalid sort field)
    @ExceptionHandler(IllegalArgumentException.class)
    public ProblemDetail handleIllegalArgument(IllegalArgumentException ex,
                                               HttpServletRequest request) {
        log.warn("Bad request: {} [path={}]", ex.getMessage(), request.getRequestURI());
        return buildProblem(HttpStatus.BAD_REQUEST, "Bad Request",
                ex.getMessage(), "BAD_REQUEST", request);
    }

    // ── Security Exceptions (Method-Level / @PreAuthorize) ────────────────────

    // Catches AccessDeniedException and its subclass AuthorizationDeniedException (Spring Security 7)
    // Matches user-service's exact 403 contract without leaking required role names
    @ExceptionHandler(AccessDeniedException.class)
    public ProblemDetail handleAccessDenied(AccessDeniedException ex,
                                            HttpServletRequest request) {
        log.warn("Access denied [method={}, path={}]: {}",
                request.getMethod(), request.getRequestURI(), ex.getMessage());
        return buildProblem(HttpStatus.FORBIDDEN, "Forbidden",
                "You do not have permission to perform this action.", "ACCESS_DENIED", request);
    }

    // ── Database Concurrency Safety Net ───────────────────────────────────────

    // Catches DB constraint races that slip past service-layer existsBy checks.
    // Reads ANSI SQLState codes from the root SQLException so raw SQL/table details never leak.
    @ExceptionHandler(DataIntegrityViolationException.class)
    public ProblemDetail handleDataIntegrityViolation(DataIntegrityViolationException ex,
                                                      HttpServletRequest request) {
        Throwable rootCause = ex.getMostSpecificCause();
        String sqlState = (rootCause instanceof SQLException sqlEx) ? sqlEx.getSQLState() : null;
        log.warn("Data integrity violation [sqlState={}, path={}]: {}",
                sqlState, request.getRequestURI(), rootCause.getMessage());

        return switch (sqlState != null ? sqlState : "") {
            case "23505" -> buildProblem(HttpStatus.CONFLICT, "Duplicate Resource",
                    "A record with the same unique value already exists.",
                    "DUPLICATE_RESOURCE", request);
            case "23503" -> buildProblem(HttpStatus.CONFLICT, "Resource Conflict",
                    "Operation blocked because related records exist or the reference is invalid.",
                    "FOREIGN_KEY_CONFLICT", request);
            case "23514" -> buildProblem(HttpStatus.BAD_REQUEST, "Validation Failed",
                    "One or more values violate data integrity rules.",
                    "CHECK_CONSTRAINT_VIOLATION", request);
            default -> buildProblem(HttpStatus.CONFLICT, "Data Conflict",
                    "The request conflicts with existing data constraints.",
                    "DATA_CONFLICT", request);
        };
    }

    // ── Validation & Request Binding ──────────────────────────────────────────

    // Handles @Valid failures on @RequestBody DTOs (both field-level and class-level constraints).
    // LinkedHashMap keeps field order deterministic and merges multiple violations per field.
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ProblemDetail handleValidationErrors(MethodArgumentNotValidException ex,
                                                HttpServletRequest request) {
        Map<String, String> fieldErrors = new LinkedHashMap<>();
        boolean onlyBindingFailures = !ex.getBindingResult().getFieldErrors().isEmpty()
                && ex.getBindingResult().getGlobalErrors().isEmpty();

        for (FieldError error : ex.getBindingResult().getFieldErrors()) {
            String message;
            if (error.isBindingFailure()) {
                message = "Invalid value for parameter '" + error.getField() + "'.";
            } else {
                onlyBindingFailures = false;
                message = error.getDefaultMessage() != null ? error.getDefaultMessage() : "Invalid value";
            }
            fieldErrors.merge(error.getField(), message, (existing, next) -> existing + "; " + next);
        }

        ex.getBindingResult().getGlobalErrors().forEach(error -> {
            String message = error.getDefaultMessage() != null ? error.getDefaultMessage() : "Invalid request";
            fieldErrors.merge(error.getObjectName(), message, (existing, next) -> existing + "; " + next);
        });

        log.debug("{} on {} item(s) [path={}]",
                onlyBindingFailures ? "Parameter binding failed" : "Request body validation failed",
                fieldErrors.size(),
                request.getRequestURI());

        ProblemDetail problem = buildProblem(
                HttpStatus.BAD_REQUEST,
                onlyBindingFailures ? "Invalid Parameter" : "Validation Failed",
                onlyBindingFailures
                        ? "One or more request parameters have invalid values."
                        : "One or more request fields are invalid.",
                onlyBindingFailures ? "INVALID_PARAMETER" : "VALIDATION_FAILED",
                request
        );
        problem.setProperty("errors", fieldErrors);
        return problem;
    }

    // Handles constraint annotations (@Min, @Max, @Positive) directly on @RequestParam/@PathVariable
    // without requiring class-level @Validated on controllers (Spring Framework 6.1+/7.x)
    @ExceptionHandler(HandlerMethodValidationException.class)
    public ProblemDetail handleMethodValidation(HandlerMethodValidationException ex,
                                                HttpServletRequest request) {
        Map<String, String> fieldErrors = new LinkedHashMap<>();
        ex.getParameterValidationResults().forEach(result -> {
            String paramName = result.getMethodParameter().getParameterName();
            String key = (paramName != null) ? paramName : "parameter";
            result.getResolvableErrors().forEach(err -> {
                String message = err.getDefaultMessage() != null ? err.getDefaultMessage() : "Invalid value";
                fieldErrors.merge(key, message, (existing, next) -> existing + "; " + next);
            });
        });

        log.debug("Method parameter validation failed on {} param(s) [path={}]",
                fieldErrors.size(), request.getRequestURI());

        ProblemDetail problem = buildProblem(HttpStatus.BAD_REQUEST, "Validation Failed",
                "One or more request parameters are invalid.", "VALIDATION_FAILED", request);
        problem.setProperty("errors", fieldErrors);
        return problem;
    }

    // Handles malformed JSON, bad number/decimal syntax, or invalid enum values in request body
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ProblemDetail handleUnreadableMessage(HttpMessageNotReadableException ex,
                                                 HttpServletRequest request) {
        log.warn("Malformed request body [path={}]: {}", request.getRequestURI(), ex.getMessage());
        return buildProblem(HttpStatus.BAD_REQUEST, "Malformed Request Body",
                "Request body is missing, malformed, or contains an invalid value type.",
                "MALFORMED_REQUEST", request);
    }

    // Handles type conversion errors such as /api/v1/products/not-a-uuid or ?minPrice=abc
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ProblemDetail handleTypeMismatch(MethodArgumentTypeMismatchException ex,
                                            HttpServletRequest request) {
        String expectedType = ex.getRequiredType() != null
                ? ex.getRequiredType().getSimpleName()
                : "valid value";
        String detail = String.format("Parameter '%s' has invalid value '%s'. Expected type: %s.",
                ex.getName(), ex.getValue(), expectedType);
        log.warn("Parameter type mismatch: {} [path={}]", detail, request.getRequestURI());
        return buildProblem(HttpStatus.BAD_REQUEST, "Invalid Parameter",
                detail, "INVALID_PARAMETER", request);
    }

    // Handles missing required query parameters (e.g., omitting ?quantity= on stock endpoints)
    @ExceptionHandler(MissingServletRequestParameterException.class)
    public ProblemDetail handleMissingParam(MissingServletRequestParameterException ex,
                                            HttpServletRequest request) {
        String detail = String.format("Required query parameter '%s' is missing.", ex.getParameterName());
        log.warn("Missing request parameter: {} [path={}]", detail, request.getRequestURI());
        return buildProblem(HttpStatus.BAD_REQUEST, "Missing Parameter",
                detail, "MISSING_PARAMETER", request);
    }

    // ── HTTP Routing Errors (Prevent Catch-All From Returning 500) ────────────

    // In Spring Boot 4 / Framework 7, unmapped URLs throw NoResourceFoundException
    @ExceptionHandler(NoResourceFoundException.class)
    public ProblemDetail handleNoResourceFound(NoResourceFoundException ex,
                                               HttpServletRequest request) {
        log.debug("Endpoint not found [method={}, path={}]", request.getMethod(), request.getRequestURI());
        return buildProblem(HttpStatus.NOT_FOUND, "Endpoint Not Found",
                "The requested endpoint does not exist.", "ENDPOINT_NOT_FOUND", request);
    }

    // Returns 405 WITH the RFC 9110 Allow header listing supported HTTP methods
    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ProblemDetail> handleMethodNotSupported(HttpRequestMethodNotSupportedException ex,
                                                                  HttpServletRequest request) {
        String detail = String.format("HTTP method '%s' is not supported for this endpoint.", ex.getMethod());
        log.warn("{} [path={}]", detail, request.getRequestURI());
        ProblemDetail problem = buildProblem(HttpStatus.METHOD_NOT_ALLOWED, "Method Not Allowed",
                detail, "METHOD_NOT_ALLOWED", request);

        HttpHeaders headers = new HttpHeaders();
        Set<HttpMethod> supported = ex.getSupportedHttpMethods();
        if (supported != null && !supported.isEmpty()) {
            headers.setAllow(supported);
        }
        return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED).headers(headers).body(problem);
    }

    // Catches Postman requests sent with an unsupported or missing Content-Type header
    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public ProblemDetail handleMediaTypeNotSupported(HttpMediaTypeNotSupportedException ex,
                                                     HttpServletRequest request) {
        String contentType = ex.getContentType() != null ? ex.getContentType().toString() : "missing";
        String detail = String.format("Content-Type '%s' is not supported. Use 'application/json'.", contentType);
        log.warn("{} [path={}]", detail, request.getRequestURI());
        return buildProblem(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "Unsupported Media Type",
                detail, "UNSUPPORTED_MEDIA_TYPE", request);
    }


    // ── Catch-All Fallback ────────────────────────────────────────────────────

    // Logs full stack trace server-side while returning a safe, generic 500 to callers
    @ExceptionHandler(Exception.class)
    public ProblemDetail handleUnexpectedException(Exception ex,
                                                   HttpServletRequest request) {
        log.error("Unhandled exception [method={}, path={}]",
                request.getMethod(), request.getRequestURI(), ex);
        return buildProblem(HttpStatus.INTERNAL_SERVER_ERROR, "Internal Server Error",
                "An unexpected error occurred. Please try again later.", "INTERNAL_ERROR", request);
    }

    // ── Helper ────────────────────────────────────────────────────────────────

    // Uses request.getRequestURI() (strips query strings) and defaults null detail to HTTP reason phrase
    private ProblemDetail buildProblem(HttpStatus status,
                                       String title,
                                       String detail,
                                       String errorCode,
                                       HttpServletRequest request) {
        String safeDetail = (detail != null) ? detail : status.getReasonPhrase();
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, safeDetail);
        problem.setTitle(title);
        setSafeInstance(problem, request.getRequestURI());
        problem.setProperty("errorCode", errorCode);
        problem.setProperty("timestamp", Instant.now());
        return problem;
    }

    // Prevents malformed request paths from throwing IllegalArgumentException inside error handling
    private void setSafeInstance(ProblemDetail problem, String requestUri) {
        if (requestUri == null || requestUri.isBlank()) {
            return;
        }
        try {
            problem.setInstance(URI.create(requestUri));
        } catch (IllegalArgumentException ignored) {
            log.debug("Skipping non-URI path for ProblemDetail instance: {}", requestUri);
        }
    }
}
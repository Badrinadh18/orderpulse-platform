package com.orderpulse.product_service.exception;

import com.orderpulse.common.exception.DuplicateResourceException;
import com.orderpulse.common.exception.ResourceNotFoundException;
import io.jsonwebtoken.JwtException;
import jakarta.persistence.OptimisticLockException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.validation.FieldError;
import org.springframework.web.HttpMediaTypeNotAcceptableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.net.URI;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Centralized RFC 9457 {@link ProblemDetail} exception handler for {@code product-service}.
 *
 * <p>Handles all exceptions thrown inside {@code DispatcherServlet} (controllers, services,
 * repositories, validation, and method-level {@code @PreAuthorize} checks). Emits the exact
 * same top-level field contract ({@code status}, {@code title}, {@code detail},
 * {@code instance}, {@code errorCode}, {@code timestamp}) as {@code common-security}'s
 * filter-chain handlers and {@code order-service}'s {@code GlobalExceptionHandler}.</p>
 *
 * <p><b>Boundary with {@code common-security}:</b> Filter-chain failures that happen before
 * {@code DispatcherServlet} (missing/expired/revoked JWTs and URL-level role blocks) are
 * handled by {@code ProblemDetailAuthenticationEntryPoint} and
 * {@code ProblemDetailAccessDeniedHandler}. Method-level {@code @PreAuthorize} denials still
 * reach {@link #handleAccessDenied} here and must remain registered.</p>
 */
@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

    /** Caps echoed query/path values to prevent oversized error payloads and log flooding. */
    private static final int MAX_ECHOED_VALUE_LENGTH = 100;

    /** RFC 6750 challenge header matching {@code ProblemDetailAuthenticationEntryPoint}. */
    private static final String WWW_AUTH_INVALID_TOKEN =
            "Bearer realm=\"orderpulse\", error=\"invalid_token\", "
                    + "error_description=\"The access token is invalid, expired, or revoked.\"";

    // ── Shared & Local Domain Exceptions ──────────────────────────────────────

    /** Maps missing or soft-deleted {@code Category}/{@code Product} lookups from {@code common-lib} to 404. */
    @ExceptionHandler(ResourceNotFoundException.class)
    public ProblemDetail handleResourceNotFound(ResourceNotFoundException ex,
                                                HttpServletRequest request) {
        log.warn("Resource not found: {} [path={}]", ex.getMessage(), request.getRequestURI());
        return buildProblem(HttpStatus.NOT_FOUND, "Resource Not Found",
                ex.getMessage(), "RESOURCE_NOT_FOUND", request);
    }

    /** Maps duplicate SKU, category name, or slug conflicts from {@code common-lib} to 409. */
    @ExceptionHandler(DuplicateResourceException.class)
    public ProblemDetail handleDuplicateResource(DuplicateResourceException ex,
                                                 HttpServletRequest request) {
        log.warn("Duplicate resource conflict: {} [path={}]", ex.getMessage(), request.getRequestURI());
        return buildProblem(HttpStatus.CONFLICT, "Duplicate Resource",
                ex.getMessage(), "DUPLICATE_RESOURCE", request);
    }

    /**
     * Maps stock shortfalls to 409 and attaches structured fields so React and
     * {@code order-service}'s OpenFeign {@code ErrorDecoder} never parse error strings.
     * Uses the literal code because {@code product-service}'s {@link InsufficientStockException}
     * extends {@link RuntimeException} directly rather than {@code BaseDomainException}.
     */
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

    /** Maps semantic state conflicts (e.g., hiding a category that still has active products) to 409. */
    @ExceptionHandler(IllegalStateException.class)
    public ProblemDetail handleIllegalState(IllegalStateException ex,
                                            HttpServletRequest request) {
        log.warn("State conflict: {} [path={}]", ex.getMessage(), request.getRequestURI());
        return buildProblem(HttpStatus.CONFLICT, "Resource Conflict",
                ex.getMessage(), "RESOURCE_CONFLICT", request);
    }

    /** Maps invalid service-level arguments (e.g., {@code minPrice > maxPrice}, invalid sort field) to 400. */
    @ExceptionHandler(IllegalArgumentException.class)
    public ProblemDetail handleIllegalArgument(IllegalArgumentException ex,
                                               HttpServletRequest request) {
        log.warn("Bad request: {} [path={}]", ex.getMessage(), request.getRequestURI());
        return buildProblem(HttpStatus.BAD_REQUEST, "Bad Request",
                ex.getMessage(), "BAD_REQUEST", request);
    }

    // ── Security Exceptions (Method-Level / MVC Boundary) ─────────────────────

    /**
     * Catches {@link AccessDeniedException} and Spring Security 7's
     * {@code AuthorizationDeniedException} subclass thrown by {@code @PreAuthorize}
     * (these bypass {@code common-security}'s filter-chain handler).
     * Mirrors {@code ProblemDetailAccessDeniedHandler} headers and body without leaking roles.
     */
    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<ProblemDetail> handleAccessDenied(AccessDeniedException ex,
                                                            HttpServletRequest request) {
        log.warn("Access denied [method={}, path={}]: {}",
                request.getMethod(), request.getRequestURI(), ex.getMessage());
        ProblemDetail problem = buildProblem(HttpStatus.FORBIDDEN, "Forbidden",
                "You do not have permission to perform this action.", "ACCESS_DENIED", request);

        return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(problem);
    }

    /**
     * Safety net matching {@code user-service}, {@code order-service}, and
     * {@code ProblemDetailAuthenticationEntryPoint} in case a {@link JwtException}
     * surfaces past the security filter chain inside MVC dispatch.
     */
    @ExceptionHandler(JwtException.class)
    public ResponseEntity<ProblemDetail> handleJwtException(JwtException ex,
                                                            HttpServletRequest request) {
        log.warn("Invalid JWT [path={}]: {}", request.getRequestURI(), ex.getMessage());
        ProblemDetail problem = buildProblem(HttpStatus.UNAUTHORIZED, "Invalid Token",
                "The provided access token is invalid, expired, or revoked.", "INVALID_TOKEN", request);

        return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                .header(HttpHeaders.WWW_AUTHENTICATE, WWW_AUTH_INVALID_TOKEN)
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(problem);
    }

    // ── Concurrency & Database Safety Net ─────────────────────────────────────

    /**
     * Handles {@code @Version} optimistic-locking collisions during concurrent catalog or
     * stock updates. Returns 409 so callers (including {@code order-service}) can reload
     * fresh state and retry safely.
     */
    @ExceptionHandler({OptimisticLockingFailureException.class, OptimisticLockException.class})
    public ProblemDetail handleOptimisticLock(Exception ex,
                                              HttpServletRequest request) {
        log.warn("Optimistic lock conflict [path={}]: {}", request.getRequestURI(), ex.getMessage());
        return buildProblem(HttpStatus.CONFLICT, "Concurrent Modification",
                "The resource was modified by another request. Please refresh and try again.",
                "OPTIMISTIC_LOCK_CONFLICT", request);
    }

    /**
     * Safety net for DB constraint races that slip past service-layer {@code existsBy*} checks.
     * Reads ANSI SQLState codes from the root {@link SQLException} so raw SQL statements,
     * table names, and constraint definitions never leak to clients.
     */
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
            case "23502" -> buildProblem(HttpStatus.BAD_REQUEST, "Validation Failed",
                    "A required field value is missing.",
                    "NOT_NULL_VIOLATION", request);
            case "22001" -> buildProblem(HttpStatus.BAD_REQUEST, "Validation Failed",
                    "One or more text values exceed the maximum allowed length.",
                    "VALUE_TOO_LONG", request);
            case "22003" -> buildProblem(HttpStatus.BAD_REQUEST, "Validation Failed",
                    "A numeric value is out of the supported range.",
                    "NUMERIC_VALUE_OUT_OF_RANGE", request);
            default -> buildProblem(HttpStatus.CONFLICT, "Data Conflict",
                    "The request conflicts with existing data constraints.",
                    "DATA_CONFLICT", request);
        };
    }

    // ── Validation & Request Binding ──────────────────────────────────────────

    /**
     * Handles {@code @Valid} failures on {@code @RequestBody} DTOs (field- and class-level).
     * {@link LinkedHashMap} preserves deterministic field order, merges multiple violations
     * per field, and separates pure type-binding failures from constraint violations.
     */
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

    /**
     * Handles constraint annotations ({@code @Min}, {@code @Max}, {@code @Positive}) directly
     * on {@code @RequestParam}, {@code @PathVariable}, {@code @RequestHeader}, or nested
     * bean lists without class-level {@code @Validated} (Spring Framework 6.2+/7.x), including
     * cross-parameter constraints.
     */
    @ExceptionHandler(HandlerMethodValidationException.class)
    public ProblemDetail handleMethodValidation(HandlerMethodValidationException ex,
                                                HttpServletRequest request) {
        Map<String, String> fieldErrors = new LinkedHashMap<>();

        ex.getParameterValidationResults().forEach(result -> {
            String paramName = result.getMethodParameter().getParameterName();
            String fallbackKey = (paramName != null) ? paramName : "parameter";
            result.getResolvableErrors().forEach(err -> {
                // Keep nested property paths (e.g., items[0].quantity) when validating collections
                String key = (err instanceof FieldError fieldError) ? fieldError.getField() : fallbackKey;
                String message = err.getDefaultMessage() != null ? err.getDefaultMessage() : "Invalid value";
                fieldErrors.merge(key, message, (existing, next) -> existing + "; " + next);
            });
        });

        ex.getCrossParameterValidationResults().forEach(err -> {
            String message = err.getDefaultMessage() != null ? err.getDefaultMessage() : "Invalid parameters";
            fieldErrors.merge("parameters", message, (existing, next) -> existing + "; " + next);
        });

        log.debug("Method parameter validation failed on {} item(s) [path={}]",
                fieldErrors.size(), request.getRequestURI());

        ProblemDetail problem = buildProblem(HttpStatus.BAD_REQUEST, "Validation Failed",
                "One or more request parameters are invalid.", "VALIDATION_FAILED", request);
        problem.setProperty("errors", fieldErrors);
        return problem;
    }

    /**
     * Safety net for {@code @Validated} components (controllers or services) that throw
     * {@link ConstraintViolationException} outside {@link HandlerMethodValidationException}.
     */
    @ExceptionHandler(ConstraintViolationException.class)
    public ProblemDetail handleConstraintViolation(ConstraintViolationException ex,
                                                   HttpServletRequest request) {
        Map<String, String> fieldErrors = new LinkedHashMap<>();
        for (ConstraintViolation<?> violation : ex.getConstraintViolations()) {
            String rawPath = violation.getPropertyPath() != null
                    ? violation.getPropertyPath().toString()
                    : "parameter";
            // Strip leading method prefix (e.g., "deductStock.quantity" -> "quantity")
            int lastDot = rawPath.lastIndexOf('.');
            String key = (lastDot >= 0 && lastDot < rawPath.length() - 1)
                    ? rawPath.substring(lastDot + 1)
                    : rawPath;
            String message = violation.getMessage() != null ? violation.getMessage() : "Invalid value";
            fieldErrors.merge(key, message, (existing, next) -> existing + "; " + next);
        }

        log.debug("Constraint violation on {} item(s) [path={}]",
                fieldErrors.size(), request.getRequestURI());

        ProblemDetail problem = buildProblem(HttpStatus.BAD_REQUEST, "Validation Failed",
                "One or more request values are invalid.", "VALIDATION_FAILED", request);
        problem.setProperty("errors", fieldErrors);
        return problem;
    }

    /**
     * Handles malformed JSON, invalid decimal syntax, or unknown enum values in the body.
     * Emits a generic message so internal class/package names never leak from Jackson.
     */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ProblemDetail handleUnreadableMessage(HttpMessageNotReadableException ex,
                                                 HttpServletRequest request) {
        log.warn("Malformed request body [path={}]: {}", request.getRequestURI(), ex.getMessage());
        return buildProblem(HttpStatus.BAD_REQUEST, "Malformed Request Body",
                "Request body is missing, malformed, or contains an invalid value type.",
                "MALFORMED_REQUEST", request);
    }

    /**
     * Handles conversion errors such as {@code /api/v1/products/not-a-uuid} or
     * {@code ?minPrice=abc}. Dynamically lists allowed constants for enum parameters
     * and attaches an {@code errors} map matching {@code user-service} and {@code order-service}.
     */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ProblemDetail handleTypeMismatch(MethodArgumentTypeMismatchException ex,
                                            HttpServletRequest request) {
        String paramName = ex.getName() != null ? ex.getName() : "parameter";
        String safeValue = sanitizeEchoedValue(ex.getValue());
        Class<?> requiredType = ex.getRequiredType();

        String expectation;
        if (requiredType != null && requiredType.isEnum()) {
            String allowedValues = Arrays.stream(requiredType.getEnumConstants())
                    .map(Object::toString)
                    .collect(Collectors.joining(", "));
            expectation = "Allowed values: " + allowedValues + ".";
        } else if (requiredType != null) {
            expectation = "Expected type: " + requiredType.getSimpleName() + ".";
        } else {
            expectation = "Expected a valid value.";
        }

        String detail = String.format("Parameter '%s' has invalid value '%s'. %s",
                paramName, safeValue, expectation);
        log.warn("Parameter type mismatch: {} [path={}]", detail, request.getRequestURI());

        ProblemDetail problem = buildProblem(HttpStatus.BAD_REQUEST, "Invalid Parameter",
                detail, "INVALID_PARAMETER", request);
        problem.setProperty("errors", Map.of(paramName, detail));
        return problem;
    }

    /** Handles missing required query parameters (e.g., omitting {@code ?quantity=} on stock endpoints). */
    @ExceptionHandler(MissingServletRequestParameterException.class)
    public ProblemDetail handleMissingParam(MissingServletRequestParameterException ex,
                                            HttpServletRequest request) {
        String detail = String.format("Required query parameter '%s' is missing.", ex.getParameterName());
        log.warn("Missing request parameter: {} [path={}]", detail, request.getRequestURI());
        return buildProblem(HttpStatus.BAD_REQUEST, "Missing Parameter",
                detail, "MISSING_PARAMETER", request);
    }

    /** Handles missing required HTTP headers, matching {@code user-service} and {@code order-service}. */
    @ExceptionHandler(MissingRequestHeaderException.class)
    public ProblemDetail handleMissingRequestHeader(MissingRequestHeaderException ex,
                                                    HttpServletRequest request) {
        String detail = String.format("Required header '%s' is missing.", ex.getHeaderName());
        log.warn("Missing required header: {} [path={}]", detail, request.getRequestURI());
        return buildProblem(HttpStatus.BAD_REQUEST, "Missing Header",
                detail, "MISSING_HEADER", request);
    }

    // ── HTTP Routing & Media Type Errors (Prevent Catch-All From Returning 500) ─

    /** In Spring Boot 4 / Framework 7, unmapped routes throw {@link NoResourceFoundException}. */
    @ExceptionHandler(NoResourceFoundException.class)
    public ProblemDetail handleNoResourceFound(NoResourceFoundException ex,
                                               HttpServletRequest request) {
        log.debug("Endpoint not found [method={}, path={}]", request.getMethod(), request.getRequestURI());
        return buildProblem(HttpStatus.NOT_FOUND, "Endpoint Not Found",
                "The requested endpoint does not exist.", "ENDPOINT_NOT_FOUND", request);
    }

    /**
     * Returns 405 with the RFC 9110 {@code Allow} header, lists supported HTTP methods,
     * and sets explicit {@code application/problem+json} Content-Type.
     */
    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ProblemDetail> handleMethodNotSupported(
            HttpRequestMethodNotSupportedException ex,
            HttpServletRequest request) {
        Set<HttpMethod> supported = ex.getSupportedHttpMethods();
        String supportedText = (supported == null || supported.isEmpty())
                ? ""
                : supported.stream().map(HttpMethod::name).collect(Collectors.joining(", "));
        String detail = "HTTP method '" + ex.getMethod() + "' is not supported for this endpoint."
                + (supportedText.isEmpty() ? "" : " Supported methods: " + supportedText);

        log.warn("{} [path={}]", detail, request.getRequestURI());
        ProblemDetail problem = buildProblem(HttpStatus.METHOD_NOT_ALLOWED, "Method Not Allowed",
                detail, "METHOD_NOT_ALLOWED", request);

        HttpHeaders headers = new HttpHeaders();
        if (supported != null && !supported.isEmpty()) {
            headers.setAllow(supported);
        }
        return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED)
                .headers(headers)
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(problem);
    }

    /** Catches requests sent with an unsupported or missing {@code Content-Type} header. */
    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public ProblemDetail handleMediaTypeNotSupported(HttpMediaTypeNotSupportedException ex,
                                                     HttpServletRequest request) {
        String contentType = ex.getContentType() != null ? ex.getContentType().toString() : "missing";
        String supportedTypes = ex.getSupportedMediaTypes().isEmpty()
                ? "'application/json'"
                : ex.getSupportedMediaTypes().stream()
                .map(MediaType::toString)
                .collect(Collectors.joining(", "));
        String detail = String.format("Content-Type '%s' is not supported. Supported: %s.",
                contentType, supportedTypes);
        log.warn("{} [path={}]", detail, request.getRequestURI());
        return buildProblem(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "Unsupported Media Type",
                detail, "UNSUPPORTED_MEDIA_TYPE", request);
    }

    /**
     * Prevents an incompatible {@code Accept} header (e.g., {@code Accept: text/xml}) from
     * falling into the catch-all 500 handler. Returns an empty 406 body because the client
     * explicitly declined JSON/{@code problem+json} serialization.
     */
    @ExceptionHandler(HttpMediaTypeNotAcceptableException.class)
    public ResponseEntity<Void> handleMediaTypeNotAcceptable(
            HttpMediaTypeNotAcceptableException ex,
            HttpServletRequest request) {
        log.warn("Not acceptable Accept header [path={}]: {}", request.getRequestURI(), ex.getMessage());
        return ResponseEntity.status(HttpStatus.NOT_ACCEPTABLE).build();
    }

    // ── Catch-All Fallback ────────────────────────────────────────────────────

    /** Logs full stack trace server-side while returning a safe, generic 500 to callers. */
    @ExceptionHandler(Exception.class)
    public ProblemDetail handleUnexpectedException(Exception ex,
                                                   HttpServletRequest request) {
        log.error("Unhandled exception [method={}, path={}]",
                request.getMethod(), request.getRequestURI(), ex);
        return buildProblem(HttpStatus.INTERNAL_SERVER_ERROR, "Internal Server Error",
                "An unexpected error occurred. Please try again later.", "INTERNAL_ERROR", request);
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    /**
     * Builds a standardized RFC 9457 {@link ProblemDetail} using {@code request.getRequestURI()}
     * (strips query strings) and falling back to the HTTP reason phrase when {@code detail} is null.
     */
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

    /** Skips {@code instance} if a malformed request path would fail {@link URI#create(String)}. */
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

    /** Strips CR/LF characters (log-injection guard) and caps echoed parameter length. */
    private String sanitizeEchoedValue(Object value) {
        if (value == null) {
            return "null";
        }
        String sanitized = value.toString().replace('\r', ' ').replace('\n', ' ');
        return sanitized.length() > MAX_ECHOED_VALUE_LENGTH
                ? sanitized.substring(0, MAX_ECHOED_VALUE_LENGTH) + "..."
                : sanitized;
    }
}
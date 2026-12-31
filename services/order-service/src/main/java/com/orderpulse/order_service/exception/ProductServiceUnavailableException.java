package com.orderpulse.order_service.exception;

import com.orderpulse.common.exception.BaseDomainException;
import lombok.Getter;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ResponseStatus;

import java.io.Serial;

/**
 * Thrown when a synchronous call from {@code order-service} to {@code product-service}
 * cannot complete because the downstream service is unreachable, timed out, returning
 * {@code 5xx} errors, or short-circuited by Resilience4j.
 *
 * <p><b>Business Errors Excluded:</b> Do NOT throw this exception for {@code 4xx}
 * client/business responses from {@code product-service} (such as {@code 404 Not Found}
 * or {@code 409 Conflict} insufficient stock). Those map to dedicated exceptions so
 * clients receive accurate HTTP statuses and circuit breakers do not trip on valid
 * domain rejections.</p>
 *
 * <p>Lives strictly inside {@code order-service} and extends {@link BaseDomainException}
 * (a {@link RuntimeException}) so active {@code @Transactional} boundaries roll back
 * automatically. Intercepted by {@code GlobalExceptionHandler} to return an RFC 9457
 * {@code ProblemDetail} response with HTTP {@code 503 Service Unavailable}.</p>
 */
@Getter
@ResponseStatus(HttpStatus.SERVICE_UNAVAILABLE)
public class ProductServiceUnavailableException extends BaseDomainException {

    /** Machine-readable error code aligned with {@link BaseDomainException}. */
    public static final String ERROR_CODE = "PRODUCT_SERVICE_UNAVAILABLE";

    /** Constant logical name of the downstream Eureka service. */
    public static final String DOWNSTREAM_SERVICE = "product-service";

    // Compile-time verified serialization UID (Java 14+); matches existing exception conventions
    @Serial
    private static final long serialVersionUID = 1L;

    // Structured fields read by GlobalExceptionHandler as RFC 9457 ProblemDetail properties
    private final String downstreamService;
    private final String operation;

    /**
     * Convenience constructor when no underlying exception is available
     * (for example, synthetic circuit-open handling in unit tests).
     *
     * @param operation     short logical name of the failed call (e.g., {@code "fetchProduct"}, {@code "reserveStock"})
     * @param detailMessage safe, client-facing summary (or {@code null}/blank for the default message)
     */
    public ProductServiceUnavailableException(String operation, String detailMessage) {
        this(operation, detailMessage, null);
    }

    /**
     * Canonical constructor preserving the original transport/circuit-breaker cause
     * without requiring changes to {@link BaseDomainException} in {@code common-lib}.
     *
     * <p><b>Security Note:</b> Pass only a safe, client-facing summary in
     * {@code detailMessage} — never forward raw internal hostnames, stack traces, or
     * downstream SQL/auth errors. Pass the underlying exception in {@code cause} so
     * {@code GlobalExceptionHandler} logs it server-side only.</p>
     *
     * @param operation     short logical name of the failed call (e.g., {@code "fetchProduct"}, {@code "reserveStock"})
     * @param detailMessage safe, client-facing summary (or {@code null}/blank for the default message)
     * @param cause         underlying timeout, connectivity, or {@code 5xx} exception (may be {@code null})
     */
    public ProductServiceUnavailableException(String operation,
                                              String detailMessage,
                                              Throwable cause) {
        super(ERROR_CODE, buildMessage(operation, detailMessage));
        this.downstreamService = DOWNSTREAM_SERVICE;
        this.operation = operation.trim();
        // BaseDomainException only exposes (errorCode, message); attach cause via initCause
        // so full stack traces remain intact for server-side logging without editing common-lib.
        if (cause != null) {
            initCause(cause);
        }
    }

    /**
     * Validates {@code operation} before {@code super(...)} and provides a consistent
     * fallback message when {@code detailMessage} is omitted or blank.
     */
    private static String buildMessage(String operation, String detailMessage) {
        if (operation == null || operation.isBlank()) {
            throw new IllegalArgumentException("operation must not be blank");
        }
        if (detailMessage == null || detailMessage.isBlank()) {
            return String.format(
                    "%s is temporarily unavailable while executing '%s'. Please retry shortly.",
                    DOWNSTREAM_SERVICE,
                    operation.trim()
            );
        }
        return detailMessage.trim();
    }
}
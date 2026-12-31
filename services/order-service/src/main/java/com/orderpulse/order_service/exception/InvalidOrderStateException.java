package com.orderpulse.order_service.exception;

import com.orderpulse.common.exception.BaseDomainException;
import com.orderpulse.order_service.entity.OrderStatus;
import lombok.Getter;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ResponseStatus;

import java.io.Serial;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Thrown when a requested lifecycle transition violates {@link OrderStatus}'s
 * allowed state machine (for example, cancelling a {@code SHIPPED} order or
 * marking a {@code PAYMENT_FAILED} order as {@code CONFIRMED}).
 *
 * <p>Lives strictly inside {@code order-service} (not {@code common-lib}) because
 * order lifecycle rules are domain-specific. Extends {@link BaseDomainException}
 * (a {@link RuntimeException}) so active {@code @Transactional} boundaries roll
 * back automatically and {@code GlobalExceptionHandler} can emit the machine-readable
 * {@code errorCode} alongside structured fields in an RFC 9457 {@code ProblemDetail}
 * response with HTTP {@code 409 Conflict}.</p>
 */
@Getter
@ResponseStatus(HttpStatus.CONFLICT)
public class InvalidOrderStateException extends BaseDomainException {

    /** Machine-readable error code aligned with {@link BaseDomainException}. */
    public static final String ERROR_CODE = "INVALID_ORDER_STATE";

    // Compile-time verified serialization UID (Java 14+); matches product-service conventions
    @Serial
    private static final long serialVersionUID = 1L;

    // Structured fields read by GlobalExceptionHandler as RFC 9457 ProblemDetail properties
    private final UUID orderId;
    private final String orderNumber;
    private final OrderStatus currentStatus;
    private final OrderStatus targetStatus;
    private final Set<OrderStatus> allowedNextStatuses;

    /**
     * Single canonical constructor — every field is guaranteed non-null so error
     * responses never contain ambiguous nulls.
     *
     * <p>{@code allowedNextStatuses} is derived directly from {@code currentStatus}
     * rather than passed separately so it can never drift from {@link OrderStatus}.</p>
     *
     * @param orderId       UUID of the order whose transition was rejected
     * @param orderNumber   human-readable reference (mirrors {@code skuCode} in {@code InsufficientStockException})
     * @param currentStatus order's persisted lifecycle state
     * @param targetStatus  lifecycle state requested by the caller or event handler
     */
    public InvalidOrderStateException(UUID orderId,
                                      String orderNumber,
                                      OrderStatus currentStatus,
                                      OrderStatus targetStatus) {
        super(ERROR_CODE, buildMessage(orderId, orderNumber, currentStatus, targetStatus));
        this.orderId = orderId;
        this.orderNumber = orderNumber.trim();
        this.currentStatus = currentStatus;
        this.targetStatus = targetStatus;
        this.allowedNextStatuses = currentStatus.allowedNextStatuses();
    }

    /**
     * Validates inputs and builds a clear diagnostic message before invoking {@code super(...)},
     * distinguishing terminal states from non-terminal invalid transitions.
     */
    private static String buildMessage(UUID orderId,
                                       String orderNumber,
                                       OrderStatus currentStatus,
                                       OrderStatus targetStatus) {
        Objects.requireNonNull(orderId, "orderId must not be null");
        if (orderNumber == null || orderNumber.isBlank()) {
            throw new IllegalArgumentException("orderNumber must not be blank");
        }
        Objects.requireNonNull(currentStatus, "currentStatus must not be null");
        Objects.requireNonNull(targetStatus, "targetStatus must not be null");

        String trimmedOrderNumber = orderNumber.trim();
        if (currentStatus.isTerminal()) {
            return String.format(
                    "Invalid state transition for order '%s' (id=%s): order is in terminal state %s and cannot transition to %s",
                    trimmedOrderNumber, orderId, currentStatus, targetStatus
            );
        }
        return String.format(
                "Invalid state transition for order '%s' (id=%s): cannot transition from %s to %s (allowed: %s)",
                trimmedOrderNumber, orderId, currentStatus, targetStatus, currentStatus.allowedNextStatuses()
        );
    }
}
package com.orderpulse.order_service.dto.request;

import com.orderpulse.order_service.entity.OrderStatus;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Locale;
import java.util.UUID;

/**
 * Immutable query-parameter DTO for dynamic admin order filtering, matching
 * {@code product-service}'s {@code ProductSearchCriteria} convention.
 *
 * <p>Bind in controllers via {@code @Valid @ModelAttribute OrderSearchCriteria criteria}
 * alongside Spring Data {@code Pageable}. Cross-field checks ({@code createdFrom > createdTo}
 * and {@code minTotal > maxTotal}) live in {@code OrderServiceImpl} to avoid synthetic
 * {@code @AssertTrue} query parameters.</p>
 */
public record OrderSearchCriteria(
        @Size(max = 32, message = "Order number filter must not exceed 32 characters")
        String orderNumber,

        UUID userId,
        OrderStatus status,
        Instant createdFrom,
        Instant createdTo,

        @Size(max = 100, message = "Payment transaction ID filter must not exceed 100 characters")
        String paymentTransactionId,

        @DecimalMin(value = "0.00", message = "Minimum total cannot be negative")
        @Digits(integer = 10, fraction = 2,
                message = "Minimum total must have at most 10 integer digits and 2 decimal places")
        BigDecimal minTotal,

        @DecimalMin(value = "0.00", message = "Maximum total cannot be negative")
        @Digits(integer = 10, fraction = 2,
                message = "Maximum total must have at most 10 integer digits and 2 decimal places")
        BigDecimal maxTotal
) {
    /**
     * Compact constructor executed during {@code @ModelAttribute} binding before validation:
     * strips/uppercases {@code orderNumber} and collapses blank strings to {@code null}.
     */
    public OrderSearchCriteria {
        orderNumber = normalizeOptional(orderNumber, true);
        paymentTransactionId = normalizeOptional(paymentTransactionId, false);
    }

    /**
     * Returns {@code true} when no filter field was supplied, allowing the service layer
     * to hit the index-backed {@code findAll(Pageable)} fast path directly.
     */
    public boolean isEmpty() {
        return orderNumber == null && userId == null && status == null&& paymentTransactionId == null
                && createdFrom == null && createdTo == null
                && minTotal == null && maxTotal == null;
    }

    public boolean hasOnlyStatus() {
        return status != null && orderNumber == null && userId == null
                && createdFrom == null && createdTo == null
                && minTotal == null && maxTotal == null;
    }

    private static String normalizeOptional(String value, boolean uppercase) {
        if (value == null) {
            return null;
        }
        String stripped = value.strip();
        if (stripped.isEmpty()) {
            return null;
        }
        return uppercase ? stripped.toUpperCase(Locale.ROOT) : stripped;
    }
}
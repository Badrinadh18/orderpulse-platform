package com.orderpulse.order_service.dto.request;

import jakarta.validation.constraints.Size;

/**
 * Optional request body for cancelling an order.
 *
 * <p>Stores the reason inside {@code orders.failure_reason} and propagates it in
 * downstream cancellation events. Blank input collapses to {@code null}.</p>
 */
public record CancelOrderRequest(

        @Size(max = 500, message = "Cancellation reason must not exceed 500 characters")
        String reason
) {
    public CancelOrderRequest {
        reason = normalizeOptional(reason);
    }

    private static String normalizeOptional(String value) {
        if (value == null) {
            return null;
        }
        String stripped = value.strip();
        return stripped.isEmpty() ? null : stripped;
    }
}
package com.orderpulse.order_service.dto.request;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

import java.util.UUID;

/**
 * Single line item submitted during checkout.
 *
 * <p><b>Security Note:</b> Intentionally omits {@code unitPrice}, {@code skuCode},
 * and {@code productName}. The service layer fetches authoritative snapshots from
 * {@code product-service} so clients can never tamper with prices.</p>
 *
 * <p>Uses wrapper {@link Integer} rather than primitive {@code int} so Jackson 3
 * binds missing/null values cleanly to {@code @NotNull} instead of failing with a
 * generic deserialization error.</p>
 */
public record OrderItemRequest(

        @NotNull(message = "Product ID is required")
        UUID productId,

        @NotNull(message = "Quantity is required")
        @Min(value = 1, message = "Quantity must be at least 1")
        @Max(value = 100_000, message = "Quantity per item must not exceed 100000")
        Integer quantity
) {
}
package com.orderpulse.product_service.dto.request;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * Shared request DTO for atomic inventory mutations ({@code decrement} and {@code increment}).
 *
 * <p>Pairs with dedicated endpoints backed by {@code ProductRepository.decrementStock} and
 * {@code ProductRepository.incrementStock}. Keeping the direction in the endpoint path
 * rather than inside this payload prevents negative-quantity sign-flip bugs and keeps
 * {@code @PreAuthorize} rules cleanly separated per operation.
 *
 * <p>Uses a Java 21 {@code record} for immutability. Blank {@code reason} collapses to
 * {@code null} in the compact constructor before Jakarta Bean Validation executes.
 */
@Schema(description = "Payload for atomically decrementing or incrementing product stock")
public record StockUpdateRequest(

        @Schema(
                description = "Positive number of units to deduct or add (1 to 100,000 per request)",
                example = "5",
                requiredMode = Schema.RequiredMode.REQUIRED
        )
        @NotNull(message = "Quantity is required")
        @Min(value = 1, message = "Quantity must be at least 1")
        @Max(value = 100_000, message = "Quantity per request must not exceed 100000")
        Integer quantity,

        @Schema(
                description = "Optional reason for structured audit logging (e.g., ORDER_PLACED, "
                        + "ORDER_CANCELLED, WAREHOUSE_RESTOCK); blank collapses to null",
                example = "WAREHOUSE_RESTOCK",
                requiredMode = Schema.RequiredMode.NOT_REQUIRED
        )
        @Size(max = 200, message = "Reason must not exceed 200 characters")
        String reason
) {
    /**
     * Compact constructor invoked by Jackson 3 before Bean Validation runs:
     * collapses null or whitespace-only {@code reason} to {@code null}.
     */
    public StockUpdateRequest {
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
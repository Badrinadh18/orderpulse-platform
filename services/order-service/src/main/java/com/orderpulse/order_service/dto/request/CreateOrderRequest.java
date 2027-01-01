package com.orderpulse.order_service.dto.request;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * Payload for placing a new customer order ({@code POST /api/v1/orders}).
 *
 * <p><b>Design Choices:</b></p>
 * <ul>
 *   <li>Duplicate {@code productId} checks run in {@code OrderServiceImpl} rather than
 *       throwing in the compact constructor, keeping HTTP errors as clean {@code 400}
 *       {@code ProblemDetail} responses instead of JSON parse exceptions.</li>
 *   <li>{@code userId} and {@code userEmail} are intentionally excluded — both come
 *       strictly from the verified JWT principal ({@code AuthenticatedUser}).</li>
 *   <li>{@code currency} defaults to {@code "USD"} in the entity/service when omitted.</li>
 * </ul>
 */
public record CreateOrderRequest(

        @NotEmpty(message = "Order must contain at least one item")
        @Size(max = 100, message = "Order cannot contain more than 100 line items")
        List<@NotNull(message = "Order item must not be null") @Valid OrderItemRequest> items,

        @NotBlank(message = "Shipping address is required")
        @Size(min = 5, max = 1000, message = "Shipping address must be between 5 and 1000 characters")
        String shippingAddress,

        @Size(min = 3, max = 3, message = "Currency must be a 3-letter ISO 4217 code")
        @Pattern(regexp = "^[A-Z]{3}$", message = "Currency must contain only uppercase ISO 4217 letters")
        String currency,

        @Size(max = 1000, message = "Notes must not exceed 1000 characters")
        String notes,

        @Size(min = 1, max = 64, message = "Idempotency key must not exceed 64 characters")
        @Pattern(
                regexp = "^[A-Za-z0-9_-]+$",
                message = "Idempotency key must contain only letters, numbers, hyphens, or underscores"
        )
        String idempotencyKey
) {
    /**
     * Compact constructor invoked during Jackson 3 deserialization before Bean Validation:
     * <ul>
     *   <li>Defensively copies {@code items} only when non-null and free of null elements
     *       (lets {@code @NotEmpty}/{@code @NotNull} report clean validation errors).</li>
     *   <li>Strips Unicode whitespace from {@code shippingAddress} (blank stays {@code ""}).</li>
     *   <li>Uppercases {@code currency}; blank optional fields collapse to {@code null}.</li>
     * </ul>
     */
    public CreateOrderRequest {
        if (items != null && items.stream().noneMatch(Objects::isNull)) {
            items = List.copyOf(items);
        }
        shippingAddress = shippingAddress != null ? shippingAddress.strip() : null;
        currency = normalizeOptional(currency, true);
        notes = normalizeOptional(notes, false);
        idempotencyKey = normalizeOptional(idempotencyKey, false);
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
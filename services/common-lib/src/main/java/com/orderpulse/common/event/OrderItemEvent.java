package com.orderpulse.common.event;

import java.math.BigDecimal;
import java.util.Objects;
import java.util.UUID;

/**
 * Immutable line-item snapshot carried inside {@code OrderCreatedEvent}.
 *
 * <p><b>Why this lives in {@code common-lib}:</b></p>
 * <ul>
 *   <li>Uses pure Java 21 types only (zero Spring, Kafka, or Jackson dependencies) so
 *       every microservice shares one lightweight event contract.</li>
 *   <li>Decouples downstream consumers ({@code payment-service},
 *       {@code notification-service}) from {@code order-service}'s JPA entity
 *       ({@code OrderItem}) and REST DTO ({@code OrderItemResponse}).</li>
 * </ul>
 *
 * <p><b>Why snapshot fields instead of just {@code productId} + {@code quantity}:</b></p>
 * <p>Catalog names, SKUs, and prices can change after checkout. Embedding the purchase-time
 * values keeps payment receipts and confirmation emails historically accurate without
 * forcing downstream consumers to make synchronous calls back to {@code product-service}.</p>
 *
 * <p><b>Validation &amp; Evolution Choices:</b></p>
 * <ul>
 *   <li>Runs invariants inside the compact constructor so invalid payloads fail fast on
 *       both producer construction and consumer deserialization.</li>
 *   <li>Uses {@code BigDecimal.compareTo} (scale-agnostic numeric equality) rather than
 *       {@code equals} because JSON payloads may arrive as {@code 20.0} or {@code 20.00}.</li>
 *   <li>Intentionally omits DB column length caps (e.g., 64/200) and fixed scale enforcement
 *       so future catalog column widenings or currency precision changes do not break
 *       deserialization of historical events.</li>
 * </ul>
 *
 * @param productId   logical reference to {@code product_db.products(id)} (non-null)
 * @param skuCode     uppercase SKU snapshot captured at purchase time (non-blank)
 * @param productName product display name snapshot at purchase time (non-blank)
 * @param unitPrice   authoritative unit price from {@code product-service} (non-null, {@code >= 0})
 * @param quantity    ordered unit count (primitive {@code int}; strictly {@code > 0};
 *                    Jackson 3 rejects missing/null JSON values automatically)
 * @param lineTotal   exact {@code unitPrice * quantity} snapshot (non-null, {@code >= 0})
 */
public record OrderItemEvent(
        UUID productId,
        String skuCode,
        String productName,
        BigDecimal unitPrice,
        int quantity,
        BigDecimal lineTotal
) {

    /**
     * Compact constructor executed on both manual creation and Jackson 3 deserialization.
     */
    public OrderItemEvent {
        Objects.requireNonNull(productId, "productId must not be null");
        skuCode = requireNonBlank(skuCode, "skuCode");
        productName = requireNonBlank(productName, "productName");
        unitPrice = requireNonNegative(unitPrice, "unitPrice");

        if (quantity <= 0) {
            throw new IllegalArgumentException("quantity must be greater than 0: " + quantity);
        }

        lineTotal = requireNonNegative(lineTotal, "lineTotal");

        // Mirrors chk_order_items_line_total_exact in V1__init_orders.sql
        BigDecimal expectedLineTotal = unitPrice.multiply(BigDecimal.valueOf(quantity));
        if (expectedLineTotal.compareTo(lineTotal) != 0) {
            throw new IllegalArgumentException(
                    "lineTotal (" + lineTotal
                            + ") does not match unitPrice * quantity (" + expectedLineTotal + ")");
        }
    }

    /**
     * Rejects null or whitespace-only text and strips leading/trailing Unicode whitespace.
     */
    private static String requireNonBlank(String value, String fieldName) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(fieldName + " must not be blank");
        }
        return value.strip();
    }

    /**
     * Rejects null or negative monetary amounts while permitting zero (e.g., promotional items).
     */
    private static BigDecimal requireNonNegative(BigDecimal value, String fieldName) {
        Objects.requireNonNull(value, fieldName + " must not be null");
        if (value.compareTo(BigDecimal.ZERO) < 0) {
            throw new IllegalArgumentException(fieldName + " must not be negative: " + value);
        }
        return value;
    }
}
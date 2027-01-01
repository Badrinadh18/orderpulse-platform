package com.orderpulse.common.event;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Immutable domain event published to {@link KafkaTopics#ORDER_CREATED} after a new
 * {@code PENDING} order commits to {@code order_db}.
 *
 * <p><b>Downstream Consumers:</b></p>
 * <ul>
 *   <li>{@code payment-service} — initiates payment charge for {@code totalAmount} in
 *       {@code currency} (uses {@code eventId} / {@code orderId} for idempotent processing)</li>
 *   <li>{@code notification-service} — sends the order-received confirmation email to
 *       {@code userEmail} using the embedded line-item snapshots</li>
 * </ul>
 *
 * <p><b>Why this lives in {@code common-lib}:</b></p>
 * <ul>
 *   <li>Pure Java 21 types only (zero Spring, Kafka, or Jackson dependencies), keeping
 *       {@code common-lib} lightweight across every service.</li>
 *   <li>Decouples consumers from {@code order-service}'s JPA entity ({@code Order}) and
 *       REST response DTO ({@code OrderResponse}), while embedding all checkout-time
 *       snapshots so consumers never need synchronous callbacks to {@code order-service}
 *       or {@code product-service}.</li>
 * </ul>
 *
 * <p><b>Partition Key &amp; Deduplication:</b></p>
 * <ul>
 *   <li>Publish with {@code orderId.toString()} as the Kafka record key so all lifecycle
 *       events for a given order share one partition and preserve order.</li>
 *   <li>{@code eventId} uniquely identifies this emitted event instance so consumers can
 *       safely ignore duplicate deliveries on Kafka retries.</li>
 * </ul>
 *
 * <p><b>Validation &amp; Evolution Choices:</b></p>
 * <ul>
 *   <li>Enforces core invariants in the compact constructor so malformed payloads fail fast
 *       on both producer creation and Jackson 3 deserialization.</li>
 *   <li>Uses {@code BigDecimal.compareTo} (scale-agnostic numeric equality) rather than
 *       {@code equals} because JSON payloads may arrive as {@code 100.0} or {@code 100.00}.</li>
 *   <li>Verifies {@code totalAmount} equals the exact sum of {@code items[*].lineTotal},
 *       matching {@code Order.recalculateTotal()} and {@code V1__init_orders.sql}.
 *       If taxes, shipping fees, or discounts are introduced later, add explicit subtotal
 *       and adjustment fields alongside updating this check.</li>
 *   <li>Intentionally omits DB column length caps (e.g., 32/200) and fixed scale enforcement
 *       so future column widenings do not break deserialization of historical events.</li>
 * </ul>
 *
 * @param eventId         unique event identifier for consumer idempotency (non-null)
 * @param occurredAt      UTC instant when the event was created (non-null)
 * @param orderId         aggregate root ID of the placed order (non-null; Kafka record key)
 * @param orderNumber     human-readable reference (e.g., {@code ORD-20261231-A7F3C2})
 * @param userId          logical reference to {@code user_db.users(id)} (non-null)
 * @param userEmail       customer email snapshot captured at checkout (non-blank)
 * @param totalAmount     authoritative sum of {@code items[*].lineTotal} (non-null, {@code >= 0})
 * @param currency        3-letter uppercase ISO 4217 currency code (e.g., {@code "USD"})
 * @param shippingAddress delivery address snapshot captured at checkout (non-blank)
 * @param items           non-empty, unmodifiable list of unique-product line-item snapshots
 */
public record OrderCreatedEvent(
        UUID eventId,
        Instant occurredAt,
        UUID orderId,
        String orderNumber,
        UUID userId,
        String userEmail,
        BigDecimal totalAmount,
        String currency,
        String shippingAddress,
        List<OrderItemEvent> items
) {

    /** Matches {@code chk_orders_currency_iso} in {@code V1__init_orders.sql}. */
    private static final Pattern ISO_CURRENCY_PATTERN = Pattern.compile("^[A-Z]{3}$");

    /**
     * Compact constructor executed on both manual creation and Jackson 3 deserialization.
     */
    public OrderCreatedEvent {
        Objects.requireNonNull(eventId, "eventId must not be null");
        Objects.requireNonNull(occurredAt, "occurredAt must not be null");
        Objects.requireNonNull(orderId, "orderId must not be null");
        orderNumber = requireNonBlank(orderNumber, "orderNumber");
        Objects.requireNonNull(userId, "userId must not be null");
        userEmail = requireNonBlank(userEmail, "userEmail");
        totalAmount = requireNonNegative(totalAmount, "totalAmount");
        currency = normalizeCurrency(currency);
        shippingAddress = requireNonBlank(shippingAddress, "shippingAddress");
        items = validateAndCopyItems(items);
        validateTotalMatchesItems(items, totalAmount);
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
     * Rejects null or negative monetary amounts while permitting zero.
     */
    private static BigDecimal requireNonNegative(BigDecimal value, String fieldName) {
        Objects.requireNonNull(value, fieldName + " must not be null");
        if (value.compareTo(BigDecimal.ZERO) < 0) {
            throw new IllegalArgumentException(fieldName + " must not be negative: " + value);
        }
        return value;
    }

    /**
     * Normalizes {@code currency} with {@code Locale.ROOT} (avoids locale-dependent
     * casing bugs) and enforces 3-letter uppercase ISO 4217 format.
     */
    private static String normalizeCurrency(String value) {
        String normalized = requireNonBlank(value, "currency").toUpperCase(Locale.ROOT);
        if (!ISO_CURRENCY_PATTERN.matcher(normalized).matches()) {
            throw new IllegalArgumentException(
                    "currency must be a 3-letter ISO 4217 code: " + value);
        }
        return normalized;
    }

    /**
     * Snapshots {@code items} defensively before checking contents (avoids TOCTOU if
     * a mutable list is passed), rejecting empty lists, null entries, and duplicate
     * {@code productId} values to mirror {@code idx_order_items_order_product}.
     */
    private static List<OrderItemEvent> validateAndCopyItems(List<OrderItemEvent> rawItems) {
        if (rawItems == null || rawItems.isEmpty()) {
            throw new IllegalArgumentException("items must not be null or empty");
        }

        List<OrderItemEvent> snapshot = new ArrayList<>(rawItems);
        Set<UUID> seenProductIds = new HashSet<>(snapshot.size());
        for (OrderItemEvent item : snapshot) {
            if (item == null) {
                throw new IllegalArgumentException("items must not contain null elements");
            }
            if (!seenProductIds.add(item.productId())) {
                throw new IllegalArgumentException(
                        "items must not contain duplicate productId: " + item.productId());
            }
        }
        return List.copyOf(snapshot);
    }

    /**
     * Confirms {@code totalAmount} equals the exact sum of line-item totals across
     * all items using scale-agnostic {@link BigDecimal#compareTo}.
     */
    private static void validateTotalMatchesItems(List<OrderItemEvent> validatedItems,
                                                  BigDecimal totalAmount) {
        BigDecimal expectedTotal = BigDecimal.ZERO;
        for (OrderItemEvent item : validatedItems) {
            expectedTotal = expectedTotal.add(item.lineTotal());
        }
        if (expectedTotal.compareTo(totalAmount) != 0) {
            throw new IllegalArgumentException(
                    "totalAmount (" + totalAmount
                            + ") does not match sum of item lineTotals (" + expectedTotal + ")");
        }
    }
}
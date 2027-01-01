package com.orderpulse.common.event;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Immutable domain event published to {@link KafkaTopics#ORDER_CANCELLED} after an
 * order transitions to terminal state {@code CANCELLED} and reserved product stock
 * has been restored by {@code order-service}.
 *
 * <p><b>Downstream Consumers:</b></p>
 * <ul>
 *   <li>{@code payment-service} — issues a refund for {@code paymentTransactionId}
 *       strictly when {@code refundRequired} is {@code true} (i.e., cancelled after
 *       payment had already settled from {@code CONFIRMED}); skips refund work when
 *       {@code false} (e.g., cancelled from {@code PENDING})</li>
 *   <li>{@code notification-service} — sends a cancellation confirmation email to
 *       {@code userEmail} referencing {@code orderNumber}, optional {@code reason},
 *       and refund status</li>
 * </ul>
 *
 * <p><b>Why this lives in {@code common-lib}:</b></p>
 * <ul>
 *   <li>Pure Java 21 record with zero Spring, Kafka, or Jackson dependencies so every
 *       microservice shares one lightweight event contract.</li>
 *   <li>Decouples consumers from {@code order-service}'s JPA entity ({@code Order}),
 *       lifecycle enum ({@code OrderStatus}), and REST DTOs ({@code OrderResponse} /
 *       {@code OrderSummaryResponse}).</li>
 *   <li>Embeds checkout and payment snapshots so consumers never need synchronous
 *       callbacks to {@code order-service}.</li>
 * </ul>
 *
 * <p><b>Inventory Responsibility:</b> Stock restoration is handled synchronously by
 * {@code order-service} (via {@code product-service}'s {@code PATCH .../stock/increment})
 * before/alongside cancellation; downstream consumers do not mutate inventory from
 * this event.</p>
 *
 * <p><b>Partition Key &amp; Deduplication:</b></p>
 * <ul>
 *   <li>Publish with {@code orderId.toString()} as the Kafka record key so this event
 *       lands on the same partition as {@link OrderCreatedEvent} and
 *       {@link OrderConfirmedEvent}, preserving per-order lifecycle ordering.</li>
 *   <li>{@code eventId} uniquely identifies this emission so consumers (especially
 *       {@code payment-service} when issuing refunds) can safely deduplicate retries.</li>
 * </ul>
 *
 * <p><b>Validation &amp; Evolution Choices:</b></p>
 * <ul>
 *   <li>Runs invariants inside the compact constructor so invalid payloads fail fast
 *       on both producer creation and Jackson 3 deserialization (which natively binds
 *       Java records, {@link Instant} ISO-8601 timestamps, and {@link BigDecimal}).</li>
 *   <li>{@code previousStatus} is kept as a normalized uppercase {@link String} rather
 *       than hardcoded to {@code {"PENDING", "CONFIRMED"}} so {@code common-lib} stays
 *       decoupled from {@code OrderStatus} and older consumers can still deserialize
 *       events if new cancellable states are introduced later.</li>
 *   <li>Requires a non-blank {@code paymentTransactionId} whenever
 *       {@code refundRequired} is {@code true} so {@code payment-service} never
 *       receives an actionable refund event missing its transaction reference.</li>
 *   <li>Normalizes blank {@code paymentTransactionId} and {@code reason} values to
 *       {@code null} to match {@code V1__init_orders.sql} (both columns are nullable).</li>
 *   <li>Uses {@code BigDecimal.compareTo} for sign checks so scale differences in JSON
 *       (e.g., {@code 299.9} vs. {@code 299.90}) are handled safely.</li>
 *   <li>Intentionally omits DB column length caps (e.g., 32/100/200) and strict scale-2
 *       checks so future column widenings do not break deserialization of historical
 *       events stored in Kafka.</li>
 * </ul>
 *
 * @param eventId              unique event identifier for consumer idempotency (non-null)
 * @param occurredAt           UTC instant when the event was created (non-null)
 * @param orderId              aggregate root ID of the cancelled order (non-null; Kafka record key)
 * @param orderNumber          human-readable reference (e.g., {@code ORD-20261231-A7F3C2})
 * @param userId               logical reference to {@code user_db.users(id)} (non-null)
 * @param userEmail            customer email snapshot captured at checkout (non-blank)
 * @param totalAmount          authoritative total of the cancelled order (non-null, {@code >= 0})
 * @param currency             3-letter uppercase ISO 4217 currency code (e.g., {@code "USD"})
 * @param previousStatus       status immediately prior to cancellation, normalized to uppercase
 *                             (e.g., {@code "PENDING"} or {@code "CONFIRMED"})
 * @param refundRequired       {@code true} when {@code payment-service} must issue a refund
 *                             (primitive {@code boolean}; Jackson 3 rejects missing/null JSON values)
 * @param paymentTransactionId settled payment reference preserved from {@code Order.markCancelled}
 *                             (required when {@code refundRequired} is {@code true}; otherwise nullable)
 * @param reason               optional cancellation reason recorded in {@code orders.failure_reason}
 *                             (nullable; blank collapses to {@code null})
 */
public record OrderCancelledEvent(
        UUID eventId,
        Instant occurredAt,
        UUID orderId,
        String orderNumber,
        UUID userId,
        String userEmail,
        BigDecimal totalAmount,
        String currency,
        String previousStatus,
        boolean refundRequired,
        String paymentTransactionId,
        String reason
) {

    /** Matches {@code chk_orders_currency_iso} in {@code V1__init_orders.sql}. */
    private static final Pattern ISO_CURRENCY_PATTERN = Pattern.compile("^[A-Z]{3}$");

    /**
     * Compact constructor executed on both manual creation and Jackson 3 deserialization.
     */
    public OrderCancelledEvent {
        Objects.requireNonNull(eventId, "eventId must not be null");
        Objects.requireNonNull(occurredAt, "occurredAt must not be null");
        Objects.requireNonNull(orderId, "orderId must not be null");
        orderNumber = requireNonBlank(orderNumber, "orderNumber");
        Objects.requireNonNull(userId, "userId must not be null");
        userEmail = requireNonBlank(userEmail, "userEmail");
        totalAmount = requireNonNegative(totalAmount, "totalAmount");
        currency = normalizeCurrency(currency);
        previousStatus = requireNonBlank(previousStatus, "previousStatus").toUpperCase(Locale.ROOT);
        paymentTransactionId = normalizeOptional(paymentTransactionId);
        reason = normalizeOptional(reason);

        // Mirrors Order.markConfirmed -> Order.markCancelled invariant: refundable orders always carry a tx ID
        if (refundRequired && paymentTransactionId == null) {
            throw new IllegalArgumentException(
                    "paymentTransactionId must not be blank when refundRequired is true");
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
     * Collapses null or whitespace-only optional text to {@code null} and strips
     * leading/trailing Unicode whitespace otherwise.
     */
    private static String normalizeOptional(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return value.strip();
    }

    /**
     * Rejects null or negative monetary amounts while permitting zero, matching
     * {@code chk_orders_total_non_negative} in {@code V1__init_orders.sql}.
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
}
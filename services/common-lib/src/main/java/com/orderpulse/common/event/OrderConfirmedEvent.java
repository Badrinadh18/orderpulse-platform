package com.orderpulse.common.event;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Immutable domain event published to {@link KafkaTopics#ORDER_CONFIRMED} once
 * payment settles and the order transitions from {@code PENDING} to {@code CONFIRMED}.
 *
 * <p><b>Downstream Consumers:</b></p>
 * <ul>
 *   <li>{@code notification-service} — sends the payment-confirmed / order-confirmed
 *       receipt email to {@code userEmail} referencing {@code orderNumber} and
 *       {@code paymentTransactionId}</li>
 *   <li>Future fulfillment / warehouse or analytics consumers — trigger order
 *       picking/packing without polling {@code order_db}</li>
 * </ul>
 *
 * <p><b>Why this lives in {@code common-lib}:</b></p>
 * <ul>
 *   <li>Pure Java 21 record with zero Spring, Kafka, or Jackson dependencies so every
 *       microservice shares one lightweight event contract.</li>
 *   <li>Decouples consumers from {@code order-service}'s JPA entity ({@code Order})
 *       and REST DTOs ({@code OrderResponse} / {@code OrderSummaryResponse}).</li>
 *   <li>Embeds checkout snapshots ({@code userEmail}, {@code totalAmount},
 *       {@code currency}, {@code paymentTransactionId}) so consumers never need
 *       synchronous callbacks to {@code order-service} or {@code payment-service}.</li>
 * </ul>
 *
 * <p><b>Partition Key &amp; Deduplication:</b></p>
 * <ul>
 *   <li>Publish with {@code orderId.toString()} as the Kafka record key so this event
 *       lands on the same partition as {@link OrderCreatedEvent}, preserving per-order
 *       lifecycle ordering.</li>
 *   <li>{@code eventId} uniquely identifies this emission so consumers can safely
 *       deduplicate retries.</li>
 * </ul>
 *
 * <p><b>Validation &amp; Evolution Choices:</b></p>
 * <ul>
 *   <li>Runs invariants inside the compact constructor so invalid payloads fail fast
 *       on both producer creation and Jackson 3 deserialization (which natively binds
 *       Java records, {@link Instant} ISO-8601 timestamps, and {@link BigDecimal}).</li>
 *   <li>Uses {@code BigDecimal.compareTo} for sign checks so scale differences in JSON
 *       (e.g., {@code 299.9} vs. {@code 299.90}) are handled safely.</li>
 *   <li>Intentionally omits DB column length caps (e.g., 32/100/200) and strict scale-2
 *       checks so future column widenings do not break deserialization of historical
 *       events stored in Kafka.</li>
 * </ul>
 *
 * @param eventId              unique event identifier for consumer idempotency (non-null)
 * @param occurredAt           UTC instant when the event was created (non-null)
 * @param orderId              aggregate root ID of the confirmed order (non-null; Kafka record key)
 * @param orderNumber          human-readable reference (e.g., {@code ORD-20261231-A7F3C2})
 * @param userId               logical reference to {@code user_db.users(id)} (non-null)
 * @param userEmail            customer email snapshot captured at checkout (non-blank)
 * @param totalAmount          authoritative settled order total (non-null, {@code >= 0})
 * @param currency             3-letter uppercase ISO 4217 currency code (e.g., {@code "USD"})
 * @param paymentTransactionId external/payment-service transaction reference (non-blank)
 */
public record OrderConfirmedEvent(
        UUID eventId,
        Instant occurredAt,
        UUID orderId,
        String orderNumber,
        UUID userId,
        String userEmail,
        BigDecimal totalAmount,
        String currency,
        String paymentTransactionId
) {

    /** Matches {@code chk_orders_currency_iso} in {@code V1__init_orders.sql}. */
    private static final Pattern ISO_CURRENCY_PATTERN = Pattern.compile("^[A-Z]{3}$");

    /**
     * Compact constructor executed on both manual creation and Jackson 3 deserialization.
     */
    public OrderConfirmedEvent {
        Objects.requireNonNull(eventId, "eventId must not be null");
        Objects.requireNonNull(occurredAt, "occurredAt must not be null");
        Objects.requireNonNull(orderId, "orderId must not be null");
        orderNumber = requireNonBlank(orderNumber, "orderNumber");
        Objects.requireNonNull(userId, "userId must not be null");
        userEmail = requireNonBlank(userEmail, "userEmail");
        totalAmount = requireNonNegative(totalAmount, "totalAmount");
        currency = normalizeCurrency(currency);
        paymentTransactionId = requireNonBlank(paymentTransactionId, "paymentTransactionId");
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
     * Rejects null or negative monetary amounts while permitting zero (e.g., fully
     * discounted orders), matching {@code chk_orders_total_non_negative}.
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
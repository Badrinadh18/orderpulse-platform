package com.orderpulse.common.event;

import java.time.Instant;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

/**
 * Immutable shared fulfillment milestone event published to
 * {@link KafkaTopics#ORDER_SHIPPED} ({@code status = "SHIPPED"}) and
 * {@link KafkaTopics#ORDER_DELIVERED} ({@code status = "DELIVERED"}).
 *
 * <p><b>Downstream Consumers:</b></p>
 * <ul>
 *   <li>{@code notification-service} — sends shipping-update and
 *       delivery-confirmation emails to {@code userEmail} referencing
 *       {@code orderNumber} and {@code status}</li>
 *   <li>Future analytics / tracking consumers — measure fulfillment timelines
 *       without polling {@code order_db}</li>
 * </ul>
 *
 * <p><b>Why one shared payload for two topics:</b></p>
 * <p>{@code ORDER_SHIPPED} and {@code ORDER_DELIVERED} carry identical fields
 * and downstream needs. Keeping separate topics preserves uniform per-topic
 * contracts while reusing one record avoids duplicate DTO boilerplate. (If
 * carrier/tracking fields are added for {@code SHIPPED} later, split into
 * dedicated events at that point without breaking {@code DELIVERED}.)</p>
 *
 * <p><b>Why this lives in {@code common-lib}:</b></p>
 * <ul>
 *   <li>Pure Java 21 record with zero Spring, Kafka, or Jackson dependencies so
 *       every microservice shares one lightweight event contract.</li>
 *   <li>Decouples consumers from {@code order-service}'s JPA entity ({@code Order}),
 *       lifecycle enum ({@code OrderStatus}), and REST DTOs.</li>
 *   <li>Embeds {@code orderNumber} and {@code userEmail} snapshots so consumers
 *       never need synchronous callbacks to {@code order-service}.</li>
 * </ul>
 *
 * <p><b>Why monetary and address fields are omitted:</b></p>
 * <p>Fulfillment milestone notifications do not settle charges, issue refunds, or
 * recompute totals; keeping the payload minimal reduces PII exposure on Kafka
 * topics (only {@code userEmail} is carried for notification routing).</p>
 *
 * <p><b>Partition Key &amp; Deduplication:</b></p>
 * <ul>
 *   <li>Publish with {@code orderId.toString()} as the Kafka record key so this
 *       event lands on the same partition as {@link OrderCreatedEvent} and
 *       {@link OrderConfirmedEvent}, preserving per-order lifecycle ordering.</li>
 *   <li>{@code eventId} uniquely identifies this emission so consumers can safely
 *       deduplicate retries.</li>
 * </ul>
 *
 * <p><b>Validation &amp; Evolution Choices:</b></p>
 * <ul>
 *   <li>Runs invariants inside the compact constructor so invalid payloads fail
 *       fast on both producer creation and Jackson 3 deserialization (which
 *       natively binds Java records and ISO-8601 {@link Instant} values).</li>
 *   <li>{@code status} is kept as a normalized uppercase {@link String} rather
 *       than hardcoded to {@code {"SHIPPED", "DELIVERED"}} so {@code common-lib}
 *       stays decoupled from {@code OrderStatus} and older consumers remain
 *       compatible if intermediate milestones are introduced later.</li>
 *   <li>Intentionally omits DB column length caps (e.g., 30/32/200) so future
 *       column widenings do not break deserialization of historical events.</li>
 * </ul>
 *
 * @param eventId     unique event identifier for consumer idempotency (non-null)
 * @param occurredAt  UTC instant when the event was created (non-null)
 * @param orderId     aggregate root ID of the order (non-null; Kafka record key)
 * @param orderNumber human-readable reference (e.g., {@code ORD-20261231-A7F3C2})
 * @param userId      logical reference to {@code user_db.users(id)} (non-null)
 * @param userEmail   customer email snapshot captured at checkout (non-blank)
 * @param status      lifecycle milestone normalized to uppercase
 *                    ({@code "SHIPPED"} or {@code "DELIVERED"})
 */
public record OrderFulfillmentEvent(
        UUID eventId,
        Instant occurredAt,
        UUID orderId,
        String orderNumber,
        UUID userId,
        String userEmail,
        String status
) {

    /**
     * Compact constructor executed on both manual creation and Jackson 3 deserialization.
     */
    public OrderFulfillmentEvent {
        Objects.requireNonNull(eventId, "eventId must not be null");
        Objects.requireNonNull(occurredAt, "occurredAt must not be null");
        Objects.requireNonNull(orderId, "orderId must not be null");
        orderNumber = requireNonBlank(orderNumber, "orderNumber");
        Objects.requireNonNull(userId, "userId must not be null");
        userEmail = requireNonBlank(userEmail, "userEmail");
        status = requireNonBlank(status, "status").toUpperCase(Locale.ROOT);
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
}
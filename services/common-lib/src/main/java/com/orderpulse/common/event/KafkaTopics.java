package com.orderpulse.common.event;

/**
 * Central registry of Kafka topic names shared across all OrderPulse microservices.
 *
 * <p><b>Why this lives in {@code common-lib}:</b></p>
 * <ul>
 *   <li>Pure Java constants with zero Spring or Kafka dependencies, keeping
 *       {@code common-lib} lightweight for every service.</li>
 *   <li>Single source of truth so producers ({@code order-service}, {@code payment-service})
 *       and consumers ({@code notification-service}, etc.) never drift on topic strings
 *       due to typos.</li>
 * </ul>
 *
 * <p><b>Why one topic per event type?</b></p>
 * <p>Producers configure {@code spring.json.add.type.headers=false} so consumers stay
 * decoupled from producer Java class names. Assigning a dedicated topic to each event
 * guarantees a uniform JSON schema per topic, letting consumers deserialize directly
 * into their target DTO without type headers.</p>
 *
 * <p><b>Naming Convention:</b> {@code <aggregate>.<past-tense-event>} (lowercase,
 * dot-separated domain prefix, hyphen-separated multi-word event names).</p>
 *
 * <p><b>Partition Key Convention:</b> Always publish with {@code orderId.toString()}
 * as the Kafka record key so all lifecycle events for the same order route to the
 * same partition, preserving ordering per order.</p>
 */
public final class KafkaTopics {

    // ── Topics Owned & Published by order-service ─────────────────────────────

    /**
     * Published after a new {@code PENDING} order commits to {@code order_db}.
     * Consumers: {@code payment-service} (starts charge), {@code notification-service}
     * (sends order-received email).
     */
    public static final String ORDER_CREATED = "order.created";

    /**
     * Published after payment succeeds and the order transitions from
     * {@code PENDING} to {@code CONFIRMED}.
     * Consumers: {@code notification-service} (sends confirmation email).
     */
    public static final String ORDER_CONFIRMED = "order.confirmed";

    /**
     * Published after payment fails or times out and the order moves to terminal
     * state {@code PAYMENT_FAILED}.
     * Consumers: {@code notification-service} (notifies customer of failure).
     */
    public static final String ORDER_PAYMENT_FAILED = "order.payment-failed";

    /**
     * Published after an order is cancelled and reserved product stock is restored.
     * Consumers: {@code payment-service} (triggers refund when {@code refundRequired=true}),
     * {@code notification-service} (sends cancellation email).
     */
    public static final String ORDER_CANCELLED = "order.cancelled";

    /**
     * Published when a {@code CONFIRMED} order transitions to {@code SHIPPED}.
     * Consumers: {@code notification-service} (sends shipping update).
     */
    public static final String ORDER_SHIPPED = "order.shipped";

    /**
     * Published when a {@code SHIPPED} order transitions to terminal state
     * {@code DELIVERED}.
     * Consumers: {@code notification-service} (sends delivery confirmation).
     */
    public static final String ORDER_DELIVERED = "order.delivered";

    // ── Topics Reserved for payment-service (consumed later by order-service) ─

    /**
     * Published by {@code payment-service} when a charge settles successfully.
     * Consumed by {@code order-service} to call {@code markConfirmed(...)}.
     */
    public static final String PAYMENT_COMPLETED = "payment.completed";

    /**
     * Published by {@code payment-service} when a charge is declined or errors out.
     * Consumed by {@code order-service} to call {@code markPaymentFailed(...)} and
     * release reserved stock.
     */
    public static final String PAYMENT_FAILED = "payment.failed";

    /**
     * Prevents instantiation — this class exposes constants only.
     */
    private KafkaTopics() {
        throw new AssertionError("KafkaTopics is a constants holder and cannot be instantiated");
    }
}
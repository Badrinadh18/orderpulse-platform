package com.orderpulse.order_service.entity;

import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * Lifecycle states for an {@code Order} aggregate.
 *
 * <p><b>DB Sync:</b> Constant names MUST match the {@code chk_orders_status}
 * CHECK constraint in {@code V1__init_orders.sql} exactly, because Hibernate
 * persists this enum via {@code @Enumerated(EnumType.STRING)}.</p>
 *
 * <p><b>Design:</b> Kept pure and decoupled from the exception layer so the
 * entity, service layer, and future Kafka consumers share one single source of
 * truth for allowed transitions without circular dependencies.</p>
 */
public enum OrderStatus {

    /** Order persisted and product stock reserved; awaiting payment outcome. */
    PENDING("Order placed and awaiting payment confirmation"),

    /** Payment succeeded and transaction ID recorded; ready for fulfillment. */
    CONFIRMED("Payment confirmed and order ready for shipping"),

    /** Payment declined or timed out; reserved stock is released once (terminal). */
    PAYMENT_FAILED("Payment failed and reserved stock released"),

    /** Handed over to shipping carrier; customer cancellation is blocked. */
    SHIPPED("Order shipped and in transit"),

    /** Successfully delivered to customer (terminal). */
    DELIVERED("Order delivered to customer"),

    /** Cancelled before shipment; stock restored (plus refund if previously CONFIRMED). */
    CANCELLED("Order cancelled and reserved stock restored");

    /**
     * Transition table initialized in a static block after all enum constants
     * exist, avoiding forward-reference errors inside enum constructors.
     * Each entry wraps an {@link EnumSet} for O(1) bitmask membership checks.
     */
    private static final Map<OrderStatus, Set<OrderStatus>> ALLOWED_TRANSITIONS;

    static {
        EnumMap<OrderStatus, Set<OrderStatus>> map = new EnumMap<>(OrderStatus.class);

        map.put(PENDING,        immutableSet(CONFIRMED, PAYMENT_FAILED, CANCELLED));
        map.put(CONFIRMED,      immutableSet(SHIPPED, CANCELLED));
        map.put(PAYMENT_FAILED, Collections.emptySet());
        map.put(SHIPPED,        immutableSet(DELIVERED));
        map.put(DELIVERED,      Collections.emptySet());
        map.put(CANCELLED,      Collections.emptySet());

        ALLOWED_TRANSITIONS = Collections.unmodifiableMap(map);
    }

    private final String description;

    OrderStatus(String description) {
        this.description = description;
    }

    /**
     * Returns a human-readable summary suitable for logs and error details.
     */
    public String getDescription() {
        return description;
    }

    /**
     * Checks whether transitioning from this status to {@code target} is allowed.
     *
     * <p>Self-transitions (e.g., {@code CONFIRMED -> CONFIRMED}) return {@code false}.
     * Idempotent Kafka consumers should check {@code current == target} before
     * invoking this guard.</p>
     *
     * @param target desired next status
     * @return {@code true} only when {@code target} is a valid next state
     */
    public boolean canTransitionTo(OrderStatus target) {
        if (target == null) {
            return false;
        }
        return allowedNextStatuses().contains(target);
    }

    /**
     * Returns an unmodifiable set of valid next statuses (useful for 409 error details).
     * {@code getOrDefault} prevents an NPE if a constant is added before updating the map.
     */
    public Set<OrderStatus> allowedNextStatuses() {
        return ALLOWED_TRANSITIONS.getOrDefault(this, Collections.emptySet());
    }

    /**
     * Returns {@code true} when no further transitions are permitted from this state.
     */
    public boolean isTerminal() {
        return allowedNextStatuses().isEmpty();
    }

    /**
     * Convenience guard for cancellation checks across entity and service layers.
     */
    public boolean isCancellable() {
        return canTransitionTo(CANCELLED);
    }

    /**
     * Returns {@code true} when cancelling from this status requires a payment refund
     * in addition to restoring reserved product stock.
     */
    public boolean requiresRefundOnCancel() {
        return this == CONFIRMED;
    }

    private static Set<OrderStatus> immutableSet(OrderStatus first, OrderStatus... rest) {
        return Collections.unmodifiableSet(EnumSet.of(first, rest));
    }
}
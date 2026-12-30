package com.orderpulse.order_service.entity;

import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.OneToMany;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import lombok.AccessLevel;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.Hibernate;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

/**
 * Aggregate root mapped to the {@code orders} table in {@code order_db}.
 *
 * <p><b>Schema Ownership:</b> All indexes (including partial unique indexes on
 * {@code idempotency_key} and {@code payment_transaction_id}) and CHECK constraints
 * are owned by Flyway ({@code V1__init_orders.sql}); Hibernate runs with
 * {@code ddl-auto: validate}.</p>
 *
 * <p><b>Design Choices:</b></p>
 * <ul>
 *   <li>No Lombok {@code @Data} or unrestricted {@code @Setter}: prevents recursive
 *       {@code toString}/{@code hashCode} bugs on the bidirectional {@code Order <-> OrderItem}
 *       relation and protects aggregate invariants ({@code status}, {@code totalAmount}).</li>
 *   <li>{@code FetchType.LAZY} on {@code items}: avoids N+1 queries and in-memory pagination
 *       warnings on list endpoints; single-order reads fetch items via JOIN FETCH / EntityGraph.</li>
 *   <li>{@code Instant} mapped to PostgreSQL {@code TIMESTAMPTZ} for UTC-safe timestamps.</li>
 *   <li>No {@code @Lob} on {@code TEXT} columns to avoid PostgreSQL OID/CLOB mapping issues.</li>
 * </ul>
 */
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED) // Required by JPA; blocks uninitialized instantiation outside package
@Entity
@Table(name = "orders")
public class Order {

    private static final String DEFAULT_CURRENCY = "USD";
    private static final BigDecimal ZERO_AMOUNT = BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
    private static final int CURRENCY_LENGTH = 3;
    private static final int MAX_ORDER_NUMBER_LENGTH = 32;
    private static final int MAX_EMAIL_LENGTH = 200;
    private static final int MAX_PAYMENT_TX_ID_LENGTH = 100;
    private static final int MAX_IDEMPOTENCY_KEY_LENGTH = 64;

    /**
     * In-JVM UUIDv4 assigned prior to INSERT so JDBC batching remains enabled.
     * Matches PostgreSQL native UUID (16 bytes) and {@code DEFAULT gen_random_uuid()}
     * fallback in {@code V1__init_orders.sql}.
     */
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    /** Human-readable unique order reference (e.g., {@code ORD-20261231-A7F3C2}). */
    @Column(name = "order_number", nullable = false, updatable = false, length = MAX_ORDER_NUMBER_LENGTH)
    private String orderNumber;

    /** Logical reference to {@code user_db.users(id)} (no cross-database foreign key). */
    @Column(name = "user_id", nullable = false, updatable = false)
    private UUID userId;

    /** Snapshot of customer email at checkout for audit and {@code notification-service}. */
    @Column(name = "user_email", nullable = false, updatable = false, length = MAX_EMAIL_LENGTH)
    private String userEmail;

    /** Current lifecycle state; synced with {@code chk_orders_status} in PostgreSQL. */
    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 30)
    private OrderStatus status = OrderStatus.PENDING;

    /** Authoritative sum of {@code items[*].lineTotal}; always scale 2, never client-supplied. */
    @Column(name = "total_amount", nullable = false, precision = 12, scale = 2)
    private BigDecimal totalAmount = ZERO_AMOUNT;

    /** ISO 4217 3-letter uppercase code (VARCHAR(3) avoids bpchar validation mismatch). */
    @Column(name = "currency", nullable = false, updatable = false, length = CURRENCY_LENGTH)
    private String currency = DEFAULT_CURRENCY;

    /** Delivery address snapshot captured at checkout. */
    @Column(name = "shipping_address", nullable = false, columnDefinition = "TEXT")
    private String shippingAddress;

    /** Optional customer delivery instructions. */
    @Column(name = "notes", columnDefinition = "TEXT")
    private String notes;

    /** Settled payment reference populated when transitioning to {@link OrderStatus#CONFIRMED}. */
    @Column(name = "payment_transaction_id", length = MAX_PAYMENT_TX_ID_LENGTH)
    private String paymentTransactionId;

    /** Diagnostic reason recorded on payment failure or cancellation. */
    @Column(name = "failure_reason", columnDefinition = "TEXT")
    private String failureReason;

    /** Optional client retry key; uniqueness is scoped to {@code (user_id, idempotency_key)}. */
    @Column(name = "idempotency_key", updatable = false, length = MAX_IDEMPOTENCY_KEY_LENGTH)
    private String idempotencyKey;

    /**
     * Optimistic lock counter guarding against concurrent cancel vs. payment-event races.
     * Kept {@code null} on new transient instances so Spring Data JPA reliably invokes
     * {@code persist()} rather than {@code merge()}; Hibernate initializes it to {@code 0}.
     */
    @Version
    @Column(name = "version", nullable = false)
    private Long version;

    /**
     * Line items owned by this aggregate root.
     * External mutation is blocked via {@link #getItems()}; callers must use
     * {@link #addItem(OrderItem)} or {@link #removeItem(OrderItem)}.
     */
    @Getter(AccessLevel.NONE)
    @OneToMany(mappedBy = "order", cascade = CascadeType.ALL, orphanRemoval = true, fetch = FetchType.LAZY)
    private List<OrderItem> items = new ArrayList<>();

    /** UTC creation timestamp populated on INSERT by Hibernate (JVM clock, zero extra DB trip). */
    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    /** UTC last-modification timestamp updated automatically by Hibernate on every UPDATE. */
    @UpdateTimestamp
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    /**
     * Controlled builder constructor ensuring every newly created {@code Order} starts
     * in {@link OrderStatus#PENDING} with normalized fields and {@code 0.00} total until
     * items are attached via {@link #addItem(OrderItem)}.
     */
    @Builder
    private Order(String orderNumber,
                  UUID userId,
                  String userEmail,
                  String currency,
                  String shippingAddress,
                  String notes,
                  String idempotencyKey) {
        this.orderNumber = requireNonBlank(orderNumber, "orderNumber", MAX_ORDER_NUMBER_LENGTH);
        this.userId = Objects.requireNonNull(userId, "userId must not be null");
        this.userEmail = requireNonBlank(userEmail, "userEmail", MAX_EMAIL_LENGTH);
        this.currency = normalizeCurrency(currency);
        this.shippingAddress = requireNonBlank(shippingAddress, "shippingAddress", null);
        this.notes = normalizeOptional(notes);
        this.idempotencyKey = normalizeOptionalWithMax(idempotencyKey, "idempotencyKey", MAX_IDEMPOTENCY_KEY_LENGTH);
        this.status = OrderStatus.PENDING;
        this.totalAmount = ZERO_AMOUNT;
    }

    // ── Collection & Total Invariants ─────────────────────────────────────────

    /**
     * Returns an unmodifiable view of this order's line items.
     * Safe with Hibernate because field access ({@code @Id} on field) bypasses getters.
     */
    public List<OrderItem> getItems() {
        return Collections.unmodifiableList(items);
    }

    /**
     * Attaches a line item to both sides of the association, blocks duplicate products
     * (mirroring {@code idx_order_items_order_product}), and recalculates {@link #totalAmount}.
     */
    public void addItem(OrderItem item) {
        Objects.requireNonNull(item, "OrderItem must not be null");
        UUID productId = item.getProductId();
        if (productId != null && items.stream().anyMatch(existing -> productId.equals(existing.getProductId()))) {
            throw new IllegalArgumentException("Duplicate product in order: " + productId);
        }
        items.add(item);
        item.setOrder(this);
        recalculateTotal();
    }

    /**
     * Removes a line item from both sides of the association (triggers orphan removal)
     * and recalculates {@link #totalAmount}.
     */
    public void removeItem(OrderItem item) {
        if (item == null) {
            return;
        }
        if (items.remove(item)) {
            item.setOrder(null);
            recalculateTotal();
        }
    }

    /**
     * Recomputes {@link #totalAmount} from current line items with exact scale-2 decimal arithmetic.
     */
    public void recalculateTotal() {
        BigDecimal sum = BigDecimal.ZERO;
        for (OrderItem item : items) {
            if (item.getLineTotal() != null) {
                sum = sum.add(item.getLineTotal());
            }
        }
        this.totalAmount = sum.setScale(2, RoundingMode.HALF_UP);
    }

    // ── Lifecycle State Transitions ───────────────────────────────────────────

    /**
     * Confirms payment and records the settled transaction ID.
     * Service layer validates business rules first; this method enforces the aggregate invariant.
     */
    public void markConfirmed(String paymentTransactionId) {
        transitionTo(OrderStatus.CONFIRMED);
        this.paymentTransactionId = requireNonBlank(
                paymentTransactionId, "paymentTransactionId", MAX_PAYMENT_TX_ID_LENGTH);
        this.failureReason = null;
    }

    /**
     * Marks payment as failed (terminal state) and stores the diagnostic reason.
     */
    public void markPaymentFailed(String reason) {
        transitionTo(OrderStatus.PAYMENT_FAILED);
        this.failureReason = normalizeOptional(reason);
    }

    /**
     * Cancels the order (terminal state) and records the cancellation reason.
     * Intentionally preserves {@link #paymentTransactionId} so refunds remain auditable
     * when cancelling from {@link OrderStatus#CONFIRMED}.
     */
    public void markCancelled(String reason) {
        transitionTo(OrderStatus.CANCELLED);
        this.failureReason = normalizeOptional(reason);
    }

    /**
     * Marks a confirmed order as shipped; cancellation is blocked from this point forward.
     */
    public void markShipped() {
        transitionTo(OrderStatus.SHIPPED);
    }

    /**
     * Marks a shipped order as delivered (terminal state).
     */
    public void markDelivered() {
        transitionTo(OrderStatus.DELIVERED);
    }

    private void transitionTo(OrderStatus target) {
        if (!this.status.canTransitionTo(target)) {
            throw new IllegalStateException(
                    "Invalid order status transition from " + this.status + " to " + target
                            + " (allowed: " + this.status.allowedNextStatuses() + ")");
        }
        this.status = target;
    }

    // ── Input Normalization Helpers ───────────────────────────────────────────

    private static String normalizeCurrency(String value) {
        if (value == null || value.isBlank()) {
            return DEFAULT_CURRENCY;
        }
        String normalized = value.trim().toUpperCase(Locale.ROOT);
        if (!normalized.matches("^[A-Z]{3}$")) {
            throw new IllegalArgumentException("Currency must be a 3-letter ISO 4217 code: " + value);
        }
        return normalized;
    }

    private static String requireNonBlank(String value, String fieldName, Integer maxLength) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(fieldName + " must not be blank");
        }
        String trimmed = value.trim();
        if (maxLength != null && trimmed.length() > maxLength) {
            throw new IllegalArgumentException(fieldName + " exceeds max length of " + maxLength);
        }
        return trimmed;
    }

    private static String normalizeOptional(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return value.trim();
    }

    private static String normalizeOptionalWithMax(String value, String fieldName, int maxLength) {
        String normalized = normalizeOptional(value);
        if (normalized != null && normalized.length() > maxLength) {
            throw new IllegalArgumentException(fieldName + " exceeds max length of " + maxLength);
        }
        return normalized;
    }

    // ── Proxy-Safe Identity Equality & Log-Safe toString ──────────────────────

    /**
     * Compares entities strictly by non-null {@code id} using {@link Hibernate#getClass(Object)}
     * and getter access so Hibernate proxies compare accurately across sessions.
     */
    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (o == null || Hibernate.getClass(this) != Hibernate.getClass(o)) {
            return false;
        }
        Order other = (Order) o;
        return getId() != null && Objects.equals(getId(), other.getId());
    }

    /**
     * Constant class hashCode stays stable across transient -> persisted transitions
     * and between proxy subclasses and real entity instances.
     */
    @Override
    public int hashCode() {
        return Order.class.hashCode();
    }

    /**
     * Excludes lazy {@code items} (prevents LazyInitializationException / recursion)
     * and PII fields ({@code userEmail}, {@code shippingAddress}) from logs.
     */
    @Override
    public String toString() {
        return "Order{id=" + id
                + ", orderNumber='" + orderNumber + '\''
                + ", userId=" + userId
                + ", status=" + status
                + ", totalAmount=" + totalAmount
                + ", currency='" + currency + '\''
                + ", version=" + version + '}';
    }
}
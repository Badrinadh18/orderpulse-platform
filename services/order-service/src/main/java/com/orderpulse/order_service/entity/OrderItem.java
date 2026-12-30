package com.orderpulse.order_service.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.ForeignKey;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.Hibernate;
import org.hibernate.annotations.CreationTimestamp;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Immutable line-item snapshot owned by an {@link Order} aggregate root,
 * mapped to the {@code order_items} table in {@code order_db}.
 *
 * <p><b>Schema Ownership:</b> The unique index {@code idx_order_items_order_product},
 * lookup index {@code idx_order_items_product_id}, foreign key, and CHECK constraints
 * are owned by Flyway ({@code V1__init_orders.sql}); Hibernate validates only.</p>
 *
 * <p><b>Design Choices:</b></p>
 * <ul>
 *   <li>All snapshot columns are {@code updatable = false}: once placed, an order line's
 *       SKU, product name, unit price, quantity, and line total never mutate with future
 *       catalog edits.</li>
 *   <li>No Lombok {@code @Data} or public setters: {@link #setOrder(Order)} is package-private
 *       so only {@link Order#addItem(OrderItem)} and {@link Order#removeItem(OrderItem)}
 *       manage both sides of the association and recalculate {@code totalAmount}.</li>
 *   <li>{@link #lineTotal} is always computed internally from {@code unitPrice * quantity}
 *       with exact scale-2 arithmetic, matching {@code chk_order_items_line_total_exact}.</li>
 * </ul>
 */
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED) // Required by JPA; blocks uninitialized construction
@Entity
@Table(name = "order_items")
public class OrderItem {

    private static final int MAX_SKU_CODE_LENGTH = 64;
    private static final int MAX_PRODUCT_NAME_LENGTH = 200;
    private static final int MONEY_SCALE = 2;

    /** Maximum value allowed by PostgreSQL {@code NUMERIC(12, 2)}. */
    private static final BigDecimal MAX_MONETARY_AMOUNT = new BigDecimal("9999999999.99");

    /**
     * In-JVM UUIDv4 assigned prior to INSERT so JDBC batching stays enabled.
     * Matches PostgreSQL native UUID and {@code DEFAULT gen_random_uuid()} fallback.
     */
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    /**
     * Owning {@link Order} aggregate root (lazy to avoid loading parent rows needlessly).
     * {@code updatable = false} prevents re-parenting a line item to a different order;
     * orphan removal issues {@code DELETE}, not {@code UPDATE}.
     */
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(
            name = "order_id",
            nullable = false,
            updatable = false,
            foreignKey = @ForeignKey(name = "fk_order_items_order")
    )
    private Order order;

    /** Logical reference to {@code product_db.products(id)} (no cross-database foreign key). */
    @Column(name = "product_id", nullable = false, updatable = false)
    private UUID productId;

    /** Snapshot of {@code products.sku_code} captured at purchase time. */
    @Column(name = "sku_code", nullable = false, updatable = false, length = MAX_SKU_CODE_LENGTH)
    private String skuCode;

    /** Snapshot of {@code products.product_name} captured at purchase time. */
    @Column(name = "product_name", nullable = false, updatable = false, length = MAX_PRODUCT_NAME_LENGTH)
    private String productName;

    /** Authoritative unit price fetched from {@code product-service} (never client-supplied). */
    @Column(name = "unit_price", nullable = false, updatable = false, precision = 12, scale = 2)
    private BigDecimal unitPrice;

    /** Ordered unit quantity; always strictly positive ({@code > 0}). */
    @Column(name = "quantity", nullable = false, updatable = false)
    private Integer quantity;

    /** Exact precomputed {@code unitPrice * quantity} (scale 2). */
    @Column(name = "line_total", nullable = false, updatable = false, precision = 12, scale = 2)
    private BigDecimal lineTotal;

    /** UTC creation timestamp populated on INSERT by Hibernate. */
    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    /**
     * Controlled builder constructor.
     *
     * <p>{@code order} and {@code lineTotal} are intentionally excluded from the builder:
     * {@code order} must be attached via {@link Order#addItem(OrderItem)} so duplicate-product
     * and total-recalculation invariants always run, and {@code lineTotal} is derived here
     * so it cannot drift from {@code unitPrice * quantity}.</p>
     */
    @Builder
    private OrderItem(UUID productId,
                      String skuCode,
                      String productName,
                      BigDecimal unitPrice,
                      Integer quantity) {
        this.productId = Objects.requireNonNull(productId, "productId must not be null");
        this.skuCode = requireNonBlank(skuCode, "skuCode", MAX_SKU_CODE_LENGTH);
        this.productName = requireNonBlank(productName, "productName", MAX_PRODUCT_NAME_LENGTH);
        this.unitPrice = normalizeMoney(unitPrice, "unitPrice");
        this.quantity = requirePositive(quantity, "quantity");
        this.lineTotal = computeLineTotal(this.unitPrice, this.quantity);
    }

    // ── Package-Private Association Sync ──────────────────────────────────────

    /**
     * Synchronizes the owning foreign key side. Intentionally package-private so
     * external callers must go through {@link Order#addItem(OrderItem)} or
     * {@link Order#removeItem(OrderItem)}.
     */
    void setOrder(Order order) {
        this.order = order;
    }

    // ── Validation & Exact Decimal Helpers ────────────────────────────────────

    private static String requireNonBlank(String value, String fieldName, int maxLength) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(fieldName + " must not be blank");
        }
        String trimmed = value.trim();
        if (trimmed.length() > maxLength) {
            throw new IllegalArgumentException(fieldName + " exceeds max length of " + maxLength);
        }
        return trimmed;
    }

    private static Integer requirePositive(Integer value, String fieldName) {
        if (value == null || value <= 0) {
            throw new IllegalArgumentException(fieldName + " must be greater than 0");
        }
        return value;
    }

    private static BigDecimal normalizeMoney(BigDecimal value, String fieldName) {
        if (value == null) {
            throw new IllegalArgumentException(fieldName + " must not be null");
        }
        if (value.compareTo(BigDecimal.ZERO) < 0) {
            throw new IllegalArgumentException(fieldName + " must not be negative");
        }
        // UNNECESSARY rejects silent rounding if more than 2 significant decimal places arrive
        final BigDecimal normalized;
        try {
            normalized = value.setScale(MONEY_SCALE, RoundingMode.UNNECESSARY);
        } catch (ArithmeticException ex) {
            throw new IllegalArgumentException(
                    fieldName + " must have at most " + MONEY_SCALE + " decimal places: " + value, ex);
        }
        if (normalized.compareTo(MAX_MONETARY_AMOUNT) > 0) {
            throw new IllegalArgumentException(fieldName + " exceeds NUMERIC(12, 2) maximum: " + normalized);
        }
        return normalized;
    }

    private static BigDecimal computeLineTotal(BigDecimal normalizedUnitPrice, int quantity) {
        BigDecimal computed = normalizedUnitPrice
                .multiply(BigDecimal.valueOf(quantity))
                .setScale(MONEY_SCALE, RoundingMode.UNNECESSARY);
        if (computed.compareTo(MAX_MONETARY_AMOUNT) > 0) {
            throw new IllegalArgumentException("lineTotal exceeds NUMERIC(12, 2) maximum: " + computed);
        }
        return computed;
    }

    // ── Proxy-Safe Identity Equality & Log-Safe toString ──────────────────────

    /**
     * Compares entities strictly by non-null {@code id} using {@link Hibernate#getClass(Object)}
     * and getter access so Hibernate proxies compare accurately.
     */
    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (o == null || Hibernate.getClass(this) != Hibernate.getClass(o)) {
            return false;
        }
        OrderItem other = (OrderItem) o;
        return getId() != null && Objects.equals(getId(), other.getId());
    }

    /**
     * Constant class hashCode stays stable across transient -> persisted transitions
     * and between proxy subclasses and real entity instances.
     */
    @Override
    public int hashCode() {
        return OrderItem.class.hashCode();
    }

    /**
     * Excludes lazy {@code order} reference to avoid {@code LazyInitializationException}
     * and recursive formatting with {@link Order#toString()}.
     */
    @Override
    public String toString() {
        return "OrderItem{id=" + id
                + ", productId=" + productId
                + ", skuCode='" + skuCode + '\''
                + ", productName='" + productName + '\''
                + ", unitPrice=" + unitPrice
                + ", quantity=" + quantity
                + ", lineTotal=" + lineTotal + '}';
    }
}
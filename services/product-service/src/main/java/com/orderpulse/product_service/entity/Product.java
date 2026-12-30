package com.orderpulse.product_service.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * JPA entity mapped to the {@code products} table in {@code product_db}.
 *
 * <p>Stores core catalog details, unit pricing, sellable inventory, and a lazy
 * reference to its parent {@link Category}. Uses soft-delete ({@code is_active = false})
 * so historical orders can still resolve product details.
 */
@Entity
@Table(name = "products")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class Product {

    // Native PostgreSQL UUID generated automatically (matches JPA 3.1+ GenerationType.UUID)
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", updatable = false, nullable = false)
    private UUID id;

    // Unique business/warehouse code (matches idx_products_sku_code)
    @Column(name = "sku_code", nullable = false, unique = true, length = 64)
    private String skuCode;

    // Display title shown in catalog listings, carts, and orders
    @Column(name = "product_name", nullable = false, length = 200)
    private String productName;

    // Explicitly typed as TEXT to match PostgreSQL TEXT column under ddl-auto: validate
    @Column(name = "description", columnDefinition = "TEXT")
    private String description;

    // Always use BigDecimal for money — never float/double — to avoid rounding errors
    @Column(name = "unit_price", nullable = false, precision = 12, scale = 2)
    private BigDecimal unitPrice;

    // Primitive int prevents accidental null during stock arithmetic; DB CHECK enforces >= 0
    @Builder.Default
    @Column(name = "available_quantity", nullable = false)
    private int availableQuantity = 0;

    // LAZY avoids unnecessary joins/N+1 reads; paired with default_batch_fetch_size: 20
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "category_id", nullable = false)
    private Category category;

    // Optional main image URL for storefront cards
    @Column(name = "primary_image_url", length = 500)
    private String primaryImageUrl;

    // Soft-delete flag: false hides discontinued items without breaking order history
    @Builder.Default
    @Column(name = "is_active", nullable = false)
    private boolean active = true;

    // UTC timestamps matching PostgreSQL TIMESTAMPTZ
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @PrePersist
    protected void onCreate() {
        Instant now = Instant.now();
        this.createdAt = now;
        this.updatedAt = now;
    }

    @PreUpdate
    protected void onUpdate() {
        this.updatedAt = Instant.now();
    }

    // Safe entity equality: compares persistent UUIDs only so transient entities never collide
    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof Product other)) {
            return false;
        }
        return id != null && id.equals(other.getId());
    }

    // Constant per-class hash keeps entities stable inside HashSet/HashMap after persist
    @Override
    public int hashCode() {
        return getClass().hashCode();
    }
}
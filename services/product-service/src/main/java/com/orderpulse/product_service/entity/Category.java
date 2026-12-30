package com.orderpulse.product_service.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.proxy.HibernateProxy;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * JPA entity mapped to the {@code categories} table in {@code product_db}.
 *
 * <p>Represents a catalog category (e.g., Electronics, Apparel, Home).
 * Uses soft-hide ({@code is_active = false}) instead of hard deletes so
 * historical product references remain intact.
 */
@Entity
@Table(name = "categories")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class Category {

    // Native PostgreSQL UUID generated automatically as RFC 4122 UUID (Jakarta Persistence 3.2 / Hibernate 7)
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", updatable = false, nullable = false)
    private UUID id;

    // Display name shown in menus and filters (matches idx_categories_name, VARCHAR(100))
    @Column(name = "category_name", nullable = false, unique = true, length = 100)
    private String categoryName;

    // URL-safe unique handle for storefront routes (matches idx_categories_slug, VARCHAR(120))
    @Column(name = "url_slug", nullable = false, unique = true, length = 120)
    private String urlSlug;

    // Optional short category summary shown on category pages (nullable VARCHAR(500))
    @Column(name = "description", length = 500)
    private String description;

    // Soft-hide flag: false hides retired categories without breaking FK references from products
    @Builder.Default
    @Column(name = "is_active", nullable = false)
    private boolean active = true;

    // UTC timestamps matching PostgreSQL TIMESTAMPTZ columns
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    // Populates both timestamps before initial INSERT
    @PrePersist
    protected void onCreate() {
        Instant now = Instant.now();
        this.createdAt = now;
        this.updatedAt = now;
    }

    // Refreshes updated_at automatically before every UPDATE
    @PreUpdate
    protected void onUpdate() {
        this.updatedAt = Instant.now();
    }

    // Proxy-safe equality: unwraps HibernateProxy persistent class so lazy references
    // loaded via Product.category match real Category instances with the same non-null UUID
    @Override
    public final boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (o == null) {
            return false;
        }
        Class<?> oEffectiveClass = o instanceof HibernateProxy proxy
                ? proxy.getHibernateLazyInitializer().getPersistentClass()
                : o.getClass();
        Class<?> thisEffectiveClass = this instanceof HibernateProxy proxy
                ? proxy.getHibernateLazyInitializer().getPersistentClass()
                : this.getClass();
        if (thisEffectiveClass != oEffectiveClass) {
            return false;
        }
        Category other = (Category) o;
        return getId() != null && Objects.equals(getId(), other.getId());
    }

    // Constant per-persistent-class hash keeps entities stable in Sets/Maps before and after persist
    @Override
    public final int hashCode() {
        return this instanceof HibernateProxy proxy
                ? proxy.getHibernateLazyInitializer().getPersistentClass().hashCode()
                : getClass().hashCode();
    }
}
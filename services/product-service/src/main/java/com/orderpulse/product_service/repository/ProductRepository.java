package com.orderpulse.product_service.repository;

import com.orderpulse.product_service.entity.Product;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * Spring Data JPA repository for {@link Product} entities in {@code product_db}.
 *
 * <p>Extends {@link JpaSpecificationExecutor} for dynamic multi-filter catalog search
 * (keyword, category, price range, stock status, active flag) without PostgreSQL
 * nullable-parameter type errors. Uses {@link EntityGraph} to load the parent
 * {@code category} in a single {@code LEFT JOIN} under {@code open-in-view: false},
 * and atomic conditional {@code UPDATE} queries for race-free stock changes.
 */
public interface ProductRepository extends JpaRepository<Product, UUID>, JpaSpecificationExecutor<Product> {

    // Admin/internal lookup by ID (includes soft-deleted products for update/reactivation)
    // Eagerly fetches category via LEFT JOIN to prevent LazyInitializationException
    @Override
    @EntityGraph(attributePaths = "category", type = EntityGraph.EntityGraphType.LOAD)
    Optional<Product> findById(UUID id);

    // Public storefront lookup by ID (hides soft-deleted items where is_active = false)
    @EntityGraph(attributePaths = "category", type = EntityGraph.EntityGraphType.LOAD)
    Optional<Product> findByIdAndActiveTrue(UUID id);

    // Public storefront lookup by normalized uppercase SKU (hits idx_products_sku_code directly)
    @EntityGraph(attributePaths = "category", type = EntityGraph.EntityGraphType.LOAD)
    Optional<Product> findBySkuCodeAndActiveTrue(String skuCode);

    // Paginated dynamic search for both storefront and admin listings
    // Safe with SQL LIMIT/OFFSET because Product -> Category is @ManyToOne (no row duplication)
    @Override
    @EntityGraph(attributePaths = "category", type = EntityGraph.EntityGraphType.LOAD)
    Page<Product> findAll(Specification<Product> spec, Pageable pageable);

    // Create-time duplicate SKU check (service normalizes skuCode to UPPERCASE before calling)
    boolean existsBySkuCode(String skuCode);

    // Update-time duplicate SKU check (excludes current product ID so unchanged SKU passes)
    boolean existsBySkuCodeAndIdNot(String skuCode, UUID id);

    // Used by CategoryServiceImpl to block soft-hiding a category while active products exist
    boolean existsByCategoryIdAndActiveTrue(UUID categoryId);

    // Atomic conditional stock decrement (prevents overselling under concurrent orders)
    // Returns 1 if deducted, 0 if missing, inactive, or insufficient stock
    // Explicit updatedAt required because bulk JPQL UPDATE bypasses @PreUpdate callbacks
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            UPDATE Product p
            SET p.availableQuantity = p.availableQuantity - :quantity,
                p.updatedAt = :now
            WHERE p.id = :productId
              AND p.active = true
              AND p.availableQuantity >= :quantity
            """)
    int decrementStock(@Param("productId") UUID productId,
                       @Param("quantity") int quantity,
                       @Param("now") Instant now);

    // Atomic stock restore / restock (used for order cancellations, failed payments, or warehouse restock)
    // Intentionally omits p.active = true so cancelled orders for discontinued items still restock cleanly
    // Returns 1 if updated, 0 if product UUID does not exist
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            UPDATE Product p
            SET p.availableQuantity = p.availableQuantity + :quantity,
                p.updatedAt = :now
            WHERE p.id = :productId
            """)
    int incrementStock(@Param("productId") UUID productId,
                       @Param("quantity") int quantity,
                       @Param("now") Instant now);
}
package com.orderpulse.order_service.repository;

import com.orderpulse.order_service.entity.OrderItem;
import com.orderpulse.order_service.entity.OrderStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Spring Data JPA repository for read and reporting queries on {@link OrderItem}
 * ({@code order_items} table).
 *
 * <p><b>Aggregate Boundary Rule (Important):</b></p>
 * <ul>
 *   <li>Treat this repository as <b>read-only</b> in application code. Do NOT call
 *       {@code save(...)} or {@code delete(...)} directly on {@code OrderItem} rows —
 *       bypassing the {@link com.orderpulse.order_service.entity.Order} aggregate root
 *       breaks {@code total_amount} consistency and skips {@code @Version} optimistic
 *       locking. Always mutate items via {@code Order.addItem(...)} /
 *       {@code Order.removeItem(...)} and persist through {@link OrderRepository}.</li>
 *   <li>All snapshot columns on {@code OrderItem} are marked {@code updatable = false},
 *       so line items remain immutable once persisted.</li>
 * </ul>
 */
@Repository
public interface OrderItemRepository extends JpaRepository<OrderItem, UUID> {

    // ── Order-Scoped Lookups (backed by idx_order_items_order_product) ────────

    /**
     * Fetches line items for a single order in deterministic insertion order.
     * Uses the leftmost prefix ({@code order_id}) of {@code idx_order_items_order_product}.
     * Returning a {@link List} is safe here because a single order holds a bounded
     * number of line items; prefer {@link OrderRepository#findWithItemsById(UUID)} when
     * you also need the parent {@code Order}.
     */
    List<OrderItem> findByOrderIdOrderByCreatedAtAscIdAsc(UUID orderId);

    /**
     * Looks up one specific product line within an order.
     * Hits the full unique composite index {@code idx_order_items_order_product}.
     */
    Optional<OrderItem> findByOrderIdAndProductId(UUID orderId, UUID productId);

    // ── Product-Scoped Reverse Lookups (backed by idx_order_items_product_id) ─

    /**
     * Checks whether a product appears in at least one order (e.g., before hard-deleting
     * or auditing a catalog SKU). Backed by {@code idx_order_items_product_id}.
     */
    boolean existsByProductId(UUID productId);

    /**
     * Paginated reverse lookup of order lines referencing a given product.
     * Intentionally returns {@link Page} instead of {@link List} because a popular SKU
     * can appear across thousands or millions of orders.
     */
    Page<OrderItem> findByProductId(UUID productId, Pageable pageable);

    /**
     * Sums total units ordered for a product across the specified lifecycle statuses
     * (for example, {@code CONFIRMED}, {@code SHIPPED}, {@code DELIVERED} — excluding
     * {@code CANCELLED} and {@code PAYMENT_FAILED}).
     *
     * <p>{@code COALESCE(..., 0L)} matches JPQL {@code SUM(Integer)}'s {@code Long}
     * return type and prevents null-unboxing errors when no rows match.</p>
     *
     * <p><b>Caller Guard:</b> Pass a non-null, non-empty {@code statuses} collection.</p>
     */
    @Query("""
            SELECT COALESCE(SUM(i.quantity), 0L)
            FROM OrderItem i
            WHERE i.productId = :productId
              AND i.order.status IN :statuses
            """)
    long sumQuantityByProductIdAndOrderStatuses(
            @Param("productId") UUID productId,
            @Param("statuses") Collection<OrderStatus> statuses);
}
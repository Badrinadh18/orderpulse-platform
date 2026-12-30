package com.orderpulse.order_service.repository;

import com.orderpulse.order_service.entity.Order;
import com.orderpulse.order_service.entity.OrderStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Spring Data JPA repository for the {@link Order} aggregate root ({@code orders} table).
 *
 * <p><b>Pagination & Fetch Strategy:</b></p>
 * <ul>
 *   <li>{@link Order#getItems()} is {@code FetchType.LAZY} and {@code open-in-view} is
 *       {@code false}, so single-aggregate lookups use explicit {@code LEFT JOIN FETCH}
 *       queries to load the full aggregate in one round trip and prevent
 *       {@code LazyInitializationException}.</li>
 *   <li>List queries always return {@link Page} (never unbounded {@link List}) and
 *       omit {@code JOIN FETCH} on {@code items} to avoid Hibernate's in-memory
 *       pagination warning ({@code HHH90003004}). When line items are needed on a list
 *       endpoint, fetch the page first and batch-hydrate via
 *       {@link #findAllWithItemsByIdIn(Collection)}.</li>
 *   <li>For sorted admin reads without filters, use the inherited
 *       {@link #findAll(Pageable)} with {@code Sort.by(DESC, "createdAt")} to hit
 *       {@code idx_orders_created_at} directly.</li>
 *   <li>Concurrency is handled via {@code Order}'s {@code @Version} optimistic lock
 *       column rather than pessimistic DB locks, avoiding row-lock contention during
 *       OpenFeign calls to {@code product-service}.</li>
 * </ul>
 *
 * <p>Extends {@link JpaSpecificationExecutor} so dynamic admin filtering (status, user,
 * order number, date range) plugs in cleanly without modifying this interface, matching
 * {@code product-service}'s repository pattern.</p>
 */
@Repository
public interface OrderRepository extends JpaRepository<Order, UUID>, JpaSpecificationExecutor<Order> {

    // ── Single-Aggregate Lookups (with items eagerly fetched) ─────────────────

    /**
     * Loads an order with its line items in a single SQL query.
     * Used by admin reads, Kafka payment event handlers, and cancellation/ownership checks.
     */
    @Query("""
            SELECT o FROM Order o
            LEFT JOIN FETCH o.items i
            WHERE o.id = :id
            ORDER BY i.createdAt ASC, i.id ASC
            """)
    Optional<Order> findWithItemsById(@Param("id") UUID id);

    /**
     * Loads an order with its line items scoped strictly to its owning customer.
     * Supports tenant-isolated reads where non-owners receive 404.
     */
    @Query("""
            SELECT o FROM Order o
            LEFT JOIN FETCH o.items i
            WHERE o.id = :id AND o.userId = :userId
            ORDER BY i.createdAt ASC, i.id ASC
            """)
    Optional<Order> findWithItemsByIdAndUserId(@Param("id") UUID id,
                                               @Param("userId") UUID userId);

    /**
     * Loads an order with its line items by its human-readable reference number.
     * Backed by unique index {@code idx_orders_order_number}.
     */
    @Query("""
            SELECT o FROM Order o
            LEFT JOIN FETCH o.items i
            WHERE o.orderNumber = :orderNumber
            ORDER BY i.createdAt ASC, i.id ASC
            """)
    Optional<Order> findWithItemsByOrderNumber(@Param("orderNumber") String orderNumber);

    /**
     * Looks up a previously placed order for the same user and idempotency key so
     * client retries return the original order instead of creating duplicates.
     * Backed by partial unique index {@code idx_orders_user_idempotency}.
     *
     * <p><b>Caller Guard:</b> Only invoke when {@code idempotencyKey} is non-null and
     * non-blank (SQL equality against {@code NULL} never matches).</p>
     */
    @Query("""
            SELECT o FROM Order o
            LEFT JOIN FETCH o.items i
            WHERE o.userId = :userId AND o.idempotencyKey = :idempotencyKey
            ORDER BY i.createdAt ASC, i.id ASC
            """)
    Optional<Order> findWithItemsByUserIdAndIdempotencyKey(
            @Param("userId") UUID userId,
            @Param("idempotencyKey") String idempotencyKey);

    // ── Lightweight Existence, Payment Reference & Metrics Lookups ────────────

    /**
     * Fast uniqueness check used when generating a new {@code order_number}.
     * Backed by unique index {@code idx_orders_order_number}.
     */
    boolean existsByOrderNumber(String orderNumber);

    /**
     * Finds an order by settled payment transaction ID (no line items loaded).
     * Backed by partial unique index {@code idx_orders_payment_tx_id}.
     *
     * <p><b>Caller Guard:</b> Pass only a non-null, non-blank transaction ID.</p>
     */
    Optional<Order> findByPaymentTransactionId(String paymentTransactionId);

    /**
     * Checks whether a payment transaction ID is already linked to another order.
     * Backed by partial unique index {@code idx_orders_payment_tx_id}.
     */
    boolean existsByPaymentTransactionId(String paymentTransactionId);

    /**
     * Counts orders in a given lifecycle state (admin dashboards / metrics).
     * Backed by index {@code idx_orders_status_created}.
     */
    long countByStatus(OrderStatus status);

    // ── Paginated Queries (index-backed, NO collection fetch) ─────────────────

    /**
     * Returns a page of orders belonging to a specific user (summary rows, no items joined).
     * Pass {@code Sort.by(Sort.Direction.DESC, "createdAt")} to hit
     * {@code idx_orders_user_created} without an extra sort step.
     */
    Page<Order> findByUserId(UUID userId, Pageable pageable);

    /**
     * Returns a page of a user's orders filtered by status (summary rows, no items joined).
     * Powers {@code GET /api/v1/orders/me?status=...}.
     * Uses {@code idx_orders_user_created} and filters {@code status} within the user's rows.
     */
    Page<Order> findByUserIdAndStatus(UUID userId, OrderStatus status, Pageable pageable);

    /**
     * Returns a page of orders matching a given lifecycle status (summary rows, no items joined).
     * Pass {@code Sort.by(Sort.Direction.DESC, "createdAt")} to hit
     * {@code idx_orders_status_created} without an extra sort step.
     */
    Page<Order> findByStatus(OrderStatus status, Pageable pageable);

    // ── Batch Hydration for Paginated List Responses ──────────────────────────

    /**
     * Second step of safe collection pagination: loads line items for a page of order IDs
     * in a single SQL query (prevents N+1 queries and {@code HHH90003004}).
     *
     * <p><b>Caller Contract:</b></p>
     * <ul>
     *   <li>Guard against an empty {@code ids} collection before calling.</li>
     *   <li>Re-apply the page's original ID ordering in the service layer because SQL
     *       {@code IN (...)} does not guarantee row order.</li>
     * </ul>
     */
    @Query("""
            SELECT o FROM Order o
            LEFT JOIN FETCH o.items i
            WHERE o.id IN :ids
            ORDER BY i.createdAt ASC, i.id ASC
            """)
    List<Order> findAllWithItemsByIdIn(@Param("ids") Collection<UUID> ids);
}
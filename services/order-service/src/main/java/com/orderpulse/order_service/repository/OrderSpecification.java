package com.orderpulse.order_service.repository;

import com.orderpulse.order_service.dto.request.OrderSearchCriteria;
import com.orderpulse.order_service.entity.Order;
import org.springframework.data.jpa.domain.Specification;

import java.util.Locale;

/**
 * Dynamic Jakarta Criteria API predicates for admin order search via
 * {@link OrderRepository#findAll(Specification, org.springframework.data.domain.Pageable)}.
 *
 * <p><b>Why {@link Specification#unrestricted()}:</b></p>
 * <p>Spring Data JPA 3.5+ / 4.0 (Spring Boot 4) deprecated {@code Specification.where(null)}.
 * Starting from {@code Specification.unrestricted()} chains optional {@code AND} predicates
 * cleanly without producing a {@code null} specification.</p>
 *
 * <p><b>Index Usage Notes:</b></p>
 * <ul>
 *   <li>{@code userId} matches {@code idx_orders_user_created}.</li>
 *   <li>{@code status} matches {@code idx_orders_status_created}.</li>
 *   <li>{@code paymentTransactionId} uses exact equality so PostgreSQL can hit the
 *       partial unique index {@code idx_orders_payment_tx_id}.</li>
 *   <li>{@code createdAt} range predicates use {@code idx_orders_created_at} (or the
 *       second column of the composite user/status indexes).</li>
 *   <li>{@code orderNumber} uses a case-insensitive substring {@code LIKE '%...%'}
 *       for flexible admin search (cannot use the B-tree index; use
 *       {@link OrderRepository#findWithItemsByOrderNumber(String)} for exact lookups).</li>
 * </ul>
 *
 * <p><b>Security &amp; Correctness:</b></p>
 * <p>All values bind as JPA parameters (no string concatenation into JPQL/SQL), and
 * {@link #escapeLike(String)} escapes SQL {@code LIKE} wildcards ({@code \}, {@code %},
 * {@code _}) so user input cannot broaden matching or trigger unintended pattern scans.</p>
 */
public final class OrderSpecification {

    /** Escape character passed to SQL {@code LIKE ... ESCAPE '\'}. */
    private static final char LIKE_ESCAPE_CHAR = '\\';

    /**
     * Prevents instantiation — exposes static specification factory methods only.
     */
    private OrderSpecification() {
        throw new AssertionError("OrderSpecification is a utility class and cannot be instantiated");
    }

    /**
     * Builds a composite {@link Specification} combining every non-null (and non-blank)
     * filter from {@code criteria} with logical {@code AND}.
     *
     * <p>Cross-field validation ({@code createdFrom > createdTo},
     * {@code minTotal > maxTotal}) belongs in {@code OrderServiceImpl} so invalid ranges
     * fail fast with {@code 400 Bad Request} instead of silently returning empty pages.</p>
     *
     * @param criteria optional admin search filters (returns unrestricted spec if {@code null})
     * @return non-null {@link Specification} safe to pass directly to {@link OrderRepository}
     */
    public static Specification<Order> withCriteria(OrderSearchCriteria criteria) {
        Specification<Order> spec = Specification.unrestricted();
        if (criteria == null) {
            return spec;
        }

        // Case-insensitive substring match on order_number with wildcard escaping
        if (criteria.orderNumber() != null && !criteria.orderNumber().isBlank()) {
            String normalized = criteria.orderNumber().strip().toUpperCase(Locale.ROOT);
            String pattern = "%" + escapeLike(normalized) + "%";
            spec = spec.and((root, query, cb) ->
                    cb.like(cb.upper(root.get("orderNumber")), pattern, LIKE_ESCAPE_CHAR));
        }

        // Exact match on owning customer UUID (hits idx_orders_user_created)
        if (criteria.userId() != null) {
            spec = spec.and((root, query, cb) ->
                    cb.equal(root.get("userId"), criteria.userId()));
        }

        // Exact match on lifecycle status enum (hits idx_orders_status_created)
        if (criteria.status() != null) {
            spec = spec.and((root, query, cb) ->
                    cb.equal(root.get("status"), criteria.status()));
        }

        // Exact match on settled payment reference (hits partial unique idx_orders_payment_tx_id)
        if (criteria.paymentTransactionId() != null && !criteria.paymentTransactionId().isBlank()) {
            String txId = criteria.paymentTransactionId().strip();
            spec = spec.and((root, query, cb) ->
                    cb.equal(root.get("paymentTransactionId"), txId));
        }

        // Inclusive lower/upper UTC bounds on orders.created_at
        if (criteria.createdFrom() != null) {
            spec = spec.and((root, query, cb) ->
                    cb.greaterThanOrEqualTo(root.get("createdAt"), criteria.createdFrom()));
        }
        if (criteria.createdTo() != null) {
            spec = spec.and((root, query, cb) ->
                    cb.lessThanOrEqualTo(root.get("createdAt"), criteria.createdTo()));
        }

        // Inclusive lower/upper bounds on orders.total_amount
        if (criteria.minTotal() != null) {
            spec = spec.and((root, query, cb) ->
                    cb.greaterThanOrEqualTo(root.get("totalAmount"), criteria.minTotal()));
        }
        if (criteria.maxTotal() != null) {
            spec = spec.and((root, query, cb) ->
                    cb.lessThanOrEqualTo(root.get("totalAmount"), criteria.maxTotal()));
        }

        return spec;
    }

    /**
     * Escapes SQL {@code LIKE} metacharacters.
     *
     * <p>The backslash MUST be escaped first so backslashes inserted to escape
     * {@code %} and {@code _} are not doubled afterward.</p>
     */
    private static String escapeLike(String input) {
        return input
                .replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_");
    }
}
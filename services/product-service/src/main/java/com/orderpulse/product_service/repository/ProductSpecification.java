package com.orderpulse.product_service.repository;

import com.orderpulse.product_service.entity.Category;
import com.orderpulse.product_service.entity.Product;
import jakarta.persistence.criteria.Path;
import jakarta.persistence.criteria.Predicate;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * Dynamic JPA Criteria builder for {@link Product} search and catalog filtering.
 *
 * <p>Pairs with {@code ProductRepository.findAll(Specification, Pageable)} to support
 * optional combinations of filters without writing fragile nullable-parameter JPQL
 * queries (which trigger PostgreSQL {@code bytea} type errors on {@code NULL} strings).
 *
 * <p>NOTE: Business validation (such as rejecting {@code minPrice > maxPrice}) belongs
 * in {@code ProductServiceImpl} before invoking this specification.
 */
public final class ProductSpecification {

    private static final char LIKE_ESCAPE_CHAR = '\\';

    // Utility class — prevent instantiation
    private ProductSpecification() {
    }

    /**
     * Builds a composite {@link Specification} combining only non-null / non-blank filters.
     *
     * @param keyword      Optional case-insensitive substring matched against product name,
     *                     description, or SKU code
     * @param categoryId   Optional parent category UUID filter
     * @param categorySlug Optional parent category URL slug (normalized to lowercase)
     * @param minPrice     Optional inclusive lower price bound
     * @param maxPrice     Optional inclusive upper price bound
     * @param inStockOnly  When {@code true}, returns only products with {@code availableQuantity > 0}
     * @param active       {@code true} for public storefront (also requires active category),
     *                     {@code false} for soft-deleted items only, {@code null} for all (admin)
     * @return Immutable Criteria {@link Specification} safe for both data and COUNT queries
     */
    public static Specification<Product> withFilters(
            String keyword,
            UUID categoryId,
            String categorySlug,
            BigDecimal minPrice,
            BigDecimal maxPrice,
            Boolean inStockOnly,
            Boolean active) {

        return (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            Path<Category> categoryPath = root.get("category");

            // Keyword search across productName, skuCode, and description (LIKE wildcards escaped)
            if (StringUtils.hasText(keyword)) {
                String pattern = "%" + escapeLikePattern(keyword.trim().toLowerCase(Locale.ROOT)) + "%";
                Predicate nameMatch = cb.like(cb.lower(root.<String>get("productName")), pattern, LIKE_ESCAPE_CHAR);
                Predicate skuMatch = cb.like(cb.lower(root.<String>get("skuCode")), pattern, LIKE_ESCAPE_CHAR);
                Predicate descMatch = cb.like(cb.lower(root.<String>get("description")), pattern, LIKE_ESCAPE_CHAR);
                predicates.add(cb.or(nameMatch, skuMatch, descMatch));
            }

            // Navigates FK column p.category_id = ? directly without forcing an extra table join
            if (categoryId != null) {
                predicates.add(cb.equal(categoryPath.get("id"), categoryId));
            }

            // Slug filter normalized to match lowercase values stored under idx_categories_slug
            if (StringUtils.hasText(categorySlug)) {
                String normalizedSlug = categorySlug.trim().toLowerCase(Locale.ROOT);
                predicates.add(cb.equal(categoryPath.<String>get("urlSlug"), normalizedSlug));
            }

            // Inclusive price range bounds using explicit BigDecimal path typing
            if (minPrice != null) {
                predicates.add(cb.greaterThanOrEqualTo(root.<BigDecimal>get("unitPrice"), minPrice));
            }
            if (maxPrice != null) {
                predicates.add(cb.lessThanOrEqualTo(root.<BigDecimal>get("unitPrice"), maxPrice));
            }

            // Storefront "in stock" toggle (matches check constraint available_quantity >= 0)
            if (Boolean.TRUE.equals(inStockOnly)) {
                predicates.add(cb.greaterThan(root.<Integer>get("availableQuantity"), 0));
            }

            // Visibility filter: null = admin sees all; true = active product AND active category
            if (active != null) {
                predicates.add(cb.equal(root.<Boolean>get("active"), active));
                if (Boolean.TRUE.equals(active)) {
                    predicates.add(cb.equal(categoryPath.<Boolean>get("active"), Boolean.TRUE));
                }
            }

            // Pure JPA conjunction (1=1) when no filters are supplied — returns all rows cleanly
            return predicates.isEmpty()
                    ? cb.conjunction()
                    : cb.and(predicates.toArray(Predicate[]::new));
        };
    }

    /**
     * Escapes SQL LIKE metacharacters ({@code \}, {@code %}, {@code _}) so literal user input
     * like {@code "50%_off"} is matched accurately instead of acting as a wildcard.
     */
    private static String escapeLikePattern(String input) {
        return input
                .replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_");
    }
}
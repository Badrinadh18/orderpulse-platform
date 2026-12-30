package com.orderpulse.product_service.dto.request;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.util.Locale;
import java.util.UUID;

/**
 * Immutable query-parameter DTO capturing optional catalog search and filter criteria.
 *
 * <p>Intended to be bound in controllers via
 * {@code @Valid @ModelAttribute @ParameterObject ProductSearchCriteria criteria}
 * alongside Spring Data's {@code Pageable}, then passed into
 * {@code ProductSpecification.withFilters(...)}.
 *
 * <p>Deliberately omits:
 * <ul>
 *   <li>{@code active} — storefront searches always force {@code active = true} inside
 *       {@code ProductServiceImpl}; admin visibility filtering uses a dedicated query param</li>
 *   <li>{@code page}, {@code size}, and {@code sort} — handled separately via {@code Pageable}
 *       (validated against a sort-field allowlist in {@code ProductServiceImpl}) and {@code PageResponse}</li>
 * </ul>
 *
 * <p>Cross-field validation ({@code minPrice > maxPrice}) intentionally lives in
 * {@code ProductServiceImpl} rather than an {@code @AssertTrue} getter so OpenAPI never
 * exposes a synthetic boolean query parameter.
 */
@Schema(description = "Optional query parameters for filtering the product catalog")
public record ProductSearchCriteria(

        @Schema(
                description = "Case-insensitive keyword matched against product name, SKU code, or description",
                example = "headphones",
                requiredMode = Schema.RequiredMode.NOT_REQUIRED
        )
        @Size(max = 100, message = "Search keyword must not exceed 100 characters")
        String keyword,

        @Schema(
                description = "Filter by parent category UUID",
                example = "550e8400-e29b-41d4-a716-446655440000",
                requiredMode = Schema.RequiredMode.NOT_REQUIRED
        )
        UUID categoryId,

        @Schema(
                description = "Filter by parent category URL slug (normalized to lowercase)",
                example = "electronics",
                requiredMode = Schema.RequiredMode.NOT_REQUIRED
        )
        @Size(min = 2, max = 120, message = "Category slug must be between 2 and 120 characters")
        @Pattern(
                regexp = "^[a-z0-9]+(?:-[a-z0-9]+)*$",
                message = "Category slug must contain only lowercase letters, numbers, and single hyphens"
        )
        String categorySlug,

        @Schema(
                description = "Inclusive minimum unit price filter",
                example = "50.00",
                requiredMode = Schema.RequiredMode.NOT_REQUIRED
        )
        @DecimalMin(value = "0.00", message = "Minimum price cannot be negative")
        @Digits(integer = 10, fraction = 2, message = "Minimum price must have at most 10 integer digits and 2 decimal places")
        BigDecimal minPrice,

        @Schema(
                description = "Inclusive maximum unit price filter",
                example = "500.00",
                requiredMode = Schema.RequiredMode.NOT_REQUIRED
        )
        @DecimalMin(value = "0.00", message = "Maximum price cannot be negative")
        @Digits(integer = 10, fraction = 2, message = "Maximum price must have at most 10 integer digits and 2 decimal places")
        BigDecimal maxPrice,

        @Schema(
                description = "When true, returns only products with availableQuantity greater than 0",
                example = "true",
                requiredMode = Schema.RequiredMode.NOT_REQUIRED
        )
        Boolean inStockOnly
) {
    /**
     * Compact constructor invoked during Spring MVC {@code @ModelAttribute} constructor binding
     * before Jakarta Bean Validation runs:
     * <ul>
     *   <li>Strips Unicode whitespace from {@code keyword}; blank collapses to {@code null}</li>
     *   <li>Strips and lowercases {@code categorySlug} using {@code Locale.ROOT}; blank collapses to {@code null}</li>
     * </ul>
     */
    public ProductSearchCriteria {
        keyword = normalizeOptional(keyword, false);
        categorySlug = normalizeOptional(categorySlug, true);
    }

    private static String normalizeOptional(String value, boolean lowercase) {
        if (value == null) {
            return null;
        }
        String stripped = value.strip();
        if (stripped.isEmpty()) {
            return null;
        }
        return lowercase ? stripped.toLowerCase(Locale.ROOT) : stripped;
    }
}
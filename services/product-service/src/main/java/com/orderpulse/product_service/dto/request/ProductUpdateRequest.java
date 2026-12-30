package com.orderpulse.product_service.dto.request;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.util.Locale;
import java.util.UUID;

/**
 * Request DTO for full catalog-detail replacement on an existing product ({@code PUT}).
 *
 * <p>Deliberately omits {@code availableQuantity} so general metadata edits cannot overwrite
 * concurrent inventory changes—stock must move exclusively through the atomic conditional
 * {@code UPDATE} endpoints backed by {@code ProductRepository.decrementStock} and
 * {@code incrementStock}. Lifecycle state ({@code active}) is also excluded so soft-delete
 * and reactivation stay on dedicated admin endpoints.
 *
 * <p>Uses a Java 21 {@code record} with normalization in the compact constructor so
 * {@code skuCode} is always uppercase before validation and optional blanks collapse to {@code null}.
 */
@Schema(description = "Payload for updating an existing product's catalog details (excludes stock and active status)")
public record ProductUpdateRequest(

        @Schema(
                description = "Unique warehouse/business SKU code (normalized to uppercase; "
                        + "may stay unchanged for the same product ID)",
                example = "ELEC-WH-1000XM5",
                requiredMode = Schema.RequiredMode.REQUIRED
        )
        @NotBlank(message = "SKU code is required")
        @Size(min = 2, max = 64, message = "SKU code must be between 2 and 64 characters")
        @Pattern(
                regexp = "^[A-Z0-9]+(?:[-_][A-Z0-9]+)*$",
                message = "SKU code must contain only uppercase letters, numbers, and single hyphens or underscores"
        )
        String skuCode,

        @Schema(
                description = "Display title shown in catalog listings, carts, and orders",
                example = "Wireless Noise-Cancelling Headphones (Gen 2)",
                requiredMode = Schema.RequiredMode.REQUIRED
        )
        @NotBlank(message = "Product name is required")
        @Size(min = 2, max = 200, message = "Product name must be between 2 and 200 characters")
        String productName,

        @Schema(
                description = "Optional detailed product description (omitted or blank clears the field to null)",
                example = "Updated Gen 2 over-ear Bluetooth headphones with 35-hour battery life.",
                requiredMode = Schema.RequiredMode.NOT_REQUIRED
        )
        @Size(max = 5000, message = "Description must not exceed 5000 characters")
        String description,

        @Schema(
                description = "Unit selling price (up to 10 integer digits and 2 decimal places)",
                example = "319.99",
                requiredMode = Schema.RequiredMode.REQUIRED
        )
        @NotNull(message = "Unit price is required")
        @DecimalMin(value = "0.01", message = "Unit price must be at least 0.01")
        @Digits(integer = 10, fraction = 2, message = "Unit price must have at most 10 integer digits and 2 decimal places")
        BigDecimal unitPrice,

        @Schema(
                description = "UUID of an existing parent category (supports moving a product between categories)",
                example = "550e8400-e29b-41d4-a716-446655440000",
                requiredMode = Schema.RequiredMode.REQUIRED
        )
        @NotNull(message = "Category ID is required")
        UUID categoryId,

        @Schema(
                description = "Optional HTTP/HTTPS URL for the primary storefront image (omitted or blank clears to null)",
                example = "https://cdn.orderpulse.dev/products/elec-wh-1000xm5-v2.jpg",
                requiredMode = Schema.RequiredMode.NOT_REQUIRED
        )
        @Size(max = 500, message = "Primary image URL must not exceed 500 characters")
        @Pattern(
                regexp = "^https?://[^\\s/]+\\S*$",
                message = "Primary image URL must be a valid HTTP or HTTPS URL"
        )
        String primaryImageUrl
) {
    /**
     * Compact constructor invoked by Jackson 3 before Bean Validation runs:
     * <ul>
     *   <li>Strips Unicode whitespace and uppercases {@code skuCode} (blank stays {@code ""})</li>
     *   <li>Strips Unicode whitespace from {@code productName} (blank stays {@code ""})</li>
     *   <li>Collapses blank optional {@code description} and {@code primaryImageUrl} to {@code null}</li>
     * </ul>
     */
    public ProductUpdateRequest {
        skuCode = skuCode != null ? skuCode.strip().toUpperCase(Locale.ROOT) : null;
        productName = productName != null ? productName.strip() : null;
        description = normalizeOptional(description);
        primaryImageUrl = normalizeOptional(primaryImageUrl);
    }

    private static String normalizeOptional(String value) {
        if (value == null) {
            return null;
        }
        String stripped = value.strip();
        return stripped.isEmpty() ? null : stripped;
    }
}
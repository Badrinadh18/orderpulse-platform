package com.orderpulse.product_service.dto.request;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.util.Locale;
import java.util.UUID;

/**
 * Request DTO for creating a new catalog product ({@code POST}).
 *
 * <p>Uses a Java 21 {@code record} for immutability. String normalization runs inside
 * the compact constructor during Jackson 3 deserialization—before Jakarta Bean Validation
 * executes—so {@code skuCode} is always uppercase to match {@code idx_products_sku_code}
 * and blank optional fields collapse to {@code null}.
 *
 * <p>Lifecycle state ({@code active}) is intentionally excluded; newly created products
 * always start active, and soft-delete / reactivation go through dedicated admin endpoints.
 */
@Schema(description = "Payload for creating a new product in the catalog")
public record ProductCreateRequest(

        @Schema(
                description = "Unique warehouse/business SKU code (normalized to uppercase; "
                        + "letters, digits, single hyphens, or underscores)",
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
                example = "Wireless Noise-Cancelling Headphones",
                requiredMode = Schema.RequiredMode.REQUIRED
        )
        @NotBlank(message = "Product name is required")
        @Size(min = 2, max = 200, message = "Product name must be between 2 and 200 characters")
        String productName,

        @Schema(
                description = "Optional detailed product description (blank collapses to null)",
                example = "Over-ear Bluetooth headphones with 30-hour battery life and USB-C fast charging.",
                requiredMode = Schema.RequiredMode.NOT_REQUIRED
        )
        @Size(max = 5000, message = "Description must not exceed 5000 characters")
        String description,

        @Schema(
                description = "Unit selling price (up to 10 integer digits and 2 decimal places)",
                example = "299.99",
                requiredMode = Schema.RequiredMode.REQUIRED
        )
        @NotNull(message = "Unit price is required")
        @DecimalMin(value = "0.01", message = "Unit price must be at least 0.01")
        @Digits(integer = 10, fraction = 2, message = "Unit price must have at most 10 integer digits and 2 decimal places")
        BigDecimal unitPrice,

        @Schema(
                description = "Initial sellable warehouse stock quantity (0 or greater)",
                example = "50",
                requiredMode = Schema.RequiredMode.REQUIRED
        )
        @NotNull(message = "Available quantity is required")
        @PositiveOrZero(message = "Available quantity cannot be negative")
        Integer availableQuantity,

        @Schema(
                description = "UUID of an existing parent category",
                example = "550e8400-e29b-41d4-a716-446655440000",
                requiredMode = Schema.RequiredMode.REQUIRED
        )
        @NotNull(message = "Category ID is required")
        UUID categoryId,

        @Schema(
                description = "Optional HTTP/HTTPS URL for the primary storefront image (blank collapses to null)",
                example = "https://cdn.orderpulse.dev/products/elec-wh-1000xm5.jpg",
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
    public ProductCreateRequest {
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
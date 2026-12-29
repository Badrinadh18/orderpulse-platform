package com.orderpulse.product_service.dto.response;

import com.orderpulse.product_service.entity.Category;
import com.orderpulse.product_service.entity.Product;
import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Immutable API response DTO representing a catalog {@link Product} with flattened
 * parent category metadata.
 *
 * <p>Returned by public storefront endpoints (where {@code active} is always {@code true}),
 * admin endpoints (which include soft-deleted products), and internal stock mutations.
 * Decouples the REST contract and Redis cache entries ({@code product-by-id},
 * {@code product-by-sku}) from the JPA entity and lazy {@link Category} proxy.
 */
@Schema(description = "Product catalog details returned by storefront, admin, and stock endpoints")
public record ProductResponse(

        @Schema(description = "Unique product identifier (UUID)",
                example = "a3f1c2d4-8b9e-4c10-9f2a-7e6d5c4b3a21")
        UUID id,

        @Schema(description = "Unique uppercase warehouse/business SKU code",
                example = "ELEC-WH-1000XM5")
        String skuCode,

        @Schema(description = "Display title shown in catalog listings, carts, and orders",
                example = "Wireless Noise-Cancelling Headphones")
        String productName,

        @Schema(description = "Optional detailed product description (null if unset)",
                example = "Over-ear Bluetooth headphones with 30-hour battery life and USB-C fast charging.",
                nullable = true)
        String description,

        @Schema(description = "Unit selling price (scale 2)",
                example = "299.99")
        BigDecimal unitPrice,

        @Schema(description = "Current sellable warehouse stock quantity",
                example = "50")
        int availableQuantity,

        @Schema(description = "Derived convenience flag: true when availableQuantity is greater than 0",
                example = "true")
        boolean inStock,

        @Schema(description = "Parent category identifier (UUID)",
                example = "550e8400-e29b-41d4-a716-446655440000")
        UUID categoryId,

        @Schema(description = "Parent category display name",
                example = "Electronics")
        String categoryName,

        @Schema(description = "Parent category URL-safe slug",
                example = "electronics")
        String categorySlug,

        @Schema(description = "Optional primary storefront image URL (null if unset)",
                example = "https://cdn.orderpulse.dev/products/elec-wh-1000xm5.jpg",
                nullable = true)
        String primaryImageUrl,

        @Schema(description = "Visibility flag; false means the product is soft-deleted from the storefront",
                example = "true")
        boolean active,

        @Schema(description = "UTC timestamp when the product was created (ISO-8601)",
                example = "2026-12-29T08:30:00Z")
        Instant createdAt,

        @Schema(description = "UTC timestamp when the product was last modified (ISO-8601)",
                example = "2026-12-29T08:45:00Z")
        Instant updatedAt
) {
    /**
     * Maps a persistent {@link Product} entity (with its parent {@link Category} loaded)
     * to its immutable response DTO.
     *
     * <p>Reads exclusively through getters so it stays safe on Hibernate proxies; invoke
     * only after {@code category} is fetched via {@code @EntityGraph} or inside an active
     * {@code @Transactional} boundary to avoid {@code LazyInitializationException} under
     * {@code open-in-view: false}.
     */
    public static ProductResponse from(Product product) {
        Objects.requireNonNull(product, "Product must not be null");
        Category category = Objects.requireNonNull(
                product.getCategory(),
                "Product category must not be null"
        );
        int qty = product.getAvailableQuantity();
        return new ProductResponse(
                product.getId(),
                product.getSkuCode(),
                product.getProductName(),
                product.getDescription(),
                product.getUnitPrice(),
                qty,
                qty > 0,
                category.getId(),
                category.getCategoryName(),
                category.getUrlSlug(),
                product.getPrimaryImageUrl(),
                product.isActive(),
                product.getCreatedAt(),
                product.getUpdatedAt()
        );
    }
}
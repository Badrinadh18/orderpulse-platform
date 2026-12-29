package com.orderpulse.product_service.dto.response;

import com.orderpulse.product_service.entity.Category;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Immutable API response DTO representing a catalog {@link Category}.
 *
 * <p>Returned by both public storefront endpoints (where {@code active} is always {@code true})
 * and admin endpoints (which include soft-hidden categories). Decouples the REST contract
 * and Redis cache entries ({@code categories}, {@code category-by-slug}) from the JPA entity.
 */
@Schema(description = "Product category details returned by storefront and admin endpoints")
public record CategoryResponse(

        @Schema(description = "Unique category identifier (UUID)", example = "550e8400-e29b-41d4-a716-446655440000")
        UUID id,

        @Schema(description = "Display name shown in storefront navigation and filters", example = "Home Appliances")
        String categoryName,

        @Schema(description = "URL-safe unique handle for storefront category routes", example = "home-appliances")
        String urlSlug,

        @Schema(description = "Optional short summary displayed on the category page (null if unset)", example = "Kitchen, laundry, and smart home appliances.", nullable = true)
        String description,

        @Schema(description = "Visibility flag; false means the category is soft-hidden from the storefront", example = "true")
        boolean active,

        @Schema(description = "UTC timestamp when the category was created (ISO-8601)", example = "2026-12-29T08:00:00Z")
        Instant createdAt,

        @Schema(description = "UTC timestamp when the category was last modified (ISO-8601)", example = "2026-12-29T08:15:00Z")
        Instant updatedAt
) {
    /**
     * Maps a persistent {@link Category} entity to its immutable response DTO.
     *
     * <p>Reads exclusively through getters so it remains safe even if invoked on a
     * {@code HibernateProxy} inside an active persistence context.
     */
    public static CategoryResponse from(Category category) {
        Objects.requireNonNull(category, "Category must not be null");
        return new CategoryResponse(
                category.getId(),
                category.getCategoryName(),
                category.getUrlSlug(),
                category.getDescription(),
                category.isActive(),
                category.getCreatedAt(),
                category.getUpdatedAt()
        );
    }
}
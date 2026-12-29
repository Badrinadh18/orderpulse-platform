package com.orderpulse.product_service.dto.request;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.util.Locale;

/**
 * Shared request DTO for creating ({@code POST}) and updating ({@code PUT}) a catalog category.
 *
 * <p>Uses a Java 21 {@code record} for immutability. Normalization runs in the compact
 * constructor during Jackson 3 deserialization—before Jakarta Bean Validation executes—so
 * whitespace-only inputs are handled cleanly and optional blank fields collapse to {@code null}.
 *
 * <p>Lifecycle state ({@code active}) is intentionally excluded here so visibility changes
 * go through dedicated deactivate/reactivate endpoints that enforce the active-products guard.
 */
@Schema(description = "Payload for creating or updating a product category")
public record CategoryRequest(

        @Schema(
                description = "Display name shown in storefront navigation and filters",
                example = "Home Appliances",
                requiredMode = Schema.RequiredMode.REQUIRED
        )
        @NotBlank(message = "Category name is required")
        @Size(min = 2, max = 100, message = "Category name must be between 2 and 100 characters")
        String categoryName,

        @Schema(
                description = "Optional URL-safe unique handle (lowercase letters, digits, single hyphens). "
                        + "Auto-generated from categoryName if omitted or blank.",
                example = "home-appliances",
                requiredMode = Schema.RequiredMode.NOT_REQUIRED
        )
        @Size(min = 2, max = 120, message = "URL slug must be between 2 and 120 characters")
        @Pattern(
                regexp = "^[a-z0-9]+(?:-[a-z0-9]+)*$",
                message = "URL slug must contain only lowercase letters, numbers, and single hyphens"
        )
        String urlSlug,

        @Schema(
                description = "Optional short summary displayed on the category page",
                example = "Kitchen, laundry, and smart home appliances.",
                requiredMode = Schema.RequiredMode.NOT_REQUIRED
        )
        @Size(max = 500, message = "Description must not exceed 500 characters")
        String description
) {
    /**
     * Compact constructor invoked by Jackson 3 before Bean Validation runs:
     * <ul>
     *   <li>Strips Unicode whitespace from {@code categoryName} (whitespace-only becomes {@code ""})</li>
     *   <li>Normalizes {@code urlSlug} to lowercase; blank becomes {@code null} for auto-generation</li>
     *   <li>Collapses blank {@code description} to {@code null}</li>
     * </ul>
     */
    public CategoryRequest {
        categoryName = categoryName != null ? categoryName.strip() : null;
        urlSlug = normalizeOptional(urlSlug, true);
        description = normalizeOptional(description, false);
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
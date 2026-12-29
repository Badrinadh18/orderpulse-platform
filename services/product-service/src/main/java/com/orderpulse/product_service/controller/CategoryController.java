package com.orderpulse.product_service.controller;

import com.orderpulse.product_service.config.OpenApiConfig;
import com.orderpulse.product_service.dto.request.CategoryRequest;
import com.orderpulse.product_service.dto.response.CategoryResponse;
import com.orderpulse.product_service.service.CategoryService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.util.List;
import java.util.UUID;

/**
 * REST controller exposing public storefront and protected admin category endpoints.
 *
 * <p>Route layout aligns strictly with {@code SecurityConfig}:
 * <ul>
 *   <li>Public {@code GET /api/v1/categories/**} — active categories only</li>
 *   <li>Management {@code POST}/{@code PUT /api/v1/categories/**} — {@code ROLE_MANAGER} or {@code ROLE_ADMIN}</li>
 *   <li>Admin {@code /api/v1/admin/categories/**} — {@code ROLE_ADMIN} only (defense in depth: URL rule + {@code @PreAuthorize})</li>
 * </ul>
 *
 * <p>Business rules, transaction boundaries, Redis caching, and {@code INFO}-level audit logs
 * live inside {@code CategoryServiceImpl}. Class-level {@code produces} is intentionally omitted
 * so {@code GlobalExceptionHandler} can negotiate {@code application/problem+json} on errors.
 */
@Slf4j
@RestController
@RequestMapping("/api/v1")
@RequiredArgsConstructor
@Tag(name = "Categories", description = "Storefront and admin category management")
public class CategoryController {

    private static final String CATEGORIES_BASE_PATH = "/api/v1/categories";

    private final CategoryService categoryService;

    // ── Storefront Reads (Public GET, active = true only) ─────────────────────

    /**
     * Lists all active categories sorted alphabetically for storefront navigation menus.
     *
     * <p>Public endpoint (no JWT required). Empty {@code @SecurityRequirements()} overrides
     * the global {@code bearerAuth} padlock configured in {@link OpenApiConfig}. Responses
     * are cached in Redis under {@code categories::all} (30-minute TTL).
     *
     * @return {@code 200 OK} with the list of active categories
     */
    @GetMapping("/categories")
    @SecurityRequirements()
    @Operation(
            summary = "List active categories",
            description = "Returns all active categories sorted alphabetically for storefront navigation (cached 30 min)."
    )
    @ApiResponse(responseCode = "200", description = "Active categories returned")
    public ResponseEntity<List<CategoryResponse>> getActiveCategories() {
        log.debug("GET /api/v1/categories");
        return ResponseEntity.ok(categoryService.getActiveCategories());
    }

    /**
     * Fetches a single active category by its URL slug for storefront category pages.
     *
     * <p>Public endpoint (no JWT required). Accepts mixed-case slugs because
     * {@code CategoryServiceImpl} normalizes them to lowercase for both lookup and Redis
     * keying ({@code category-by-slug}, 30-minute TTL). Soft-hidden categories return {@code 404}.
     *
     * @param urlSlug non-blank URL slug (2–120 characters); triggers {@code HandlerMethodValidationException} if invalid
     * @return {@code 200 OK} with the active category, {@code 400} on invalid length/blank, or {@code 404} if missing/inactive
     */
    @GetMapping("/categories/slug/{urlSlug}")
    @SecurityRequirements()
    @Operation(
            summary = "Get active category by slug",
            description = "Fetches a single active category by its URL slug (case-insensitive; normalized in service, cached 30 min)."
    )
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Active category found"),
            @ApiResponse(
                    responseCode = "400",
                    description = "Invalid slug format",
                    content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                            schema = @Schema(implementation = ProblemDetail.class))
            ),
            @ApiResponse(
                    responseCode = "404",
                    description = "Active category not found",
                    content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                            schema = @Schema(implementation = ProblemDetail.class))
            )
    })
    public ResponseEntity<CategoryResponse> getActiveCategoryBySlug(
            @Parameter(description = "URL-safe category slug", example = "home-appliances")
            @PathVariable
            @NotBlank(message = "Category slug is required")
            @Size(min = 2, max = 120, message = "Category slug must be between 2 and 120 characters")
            String urlSlug) {
        log.debug("GET /api/v1/categories/slug/{}", urlSlug);
        return ResponseEntity.ok(categoryService.getActiveCategoryBySlug(urlSlug));
    }

    /**
     * Fetches a single active category by UUID for storefront detail or filter views.
     *
     * <p>Public endpoint (no JWT required). Intentionally uncached because storefront
     * traffic primarily resolves categories via the full menu list or URL slug.
     *
     * @param id category UUID; malformed UUIDs are converted to {@code 400} by {@code GlobalExceptionHandler}
     * @return {@code 200 OK} with the active category, or {@code 404} if missing/inactive
     */
    @GetMapping("/categories/{id}")
    @SecurityRequirements()
    @Operation(
            summary = "Get active category by ID",
            description = "Fetches a single active category by UUID for storefront detail or filter views."
    )
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Active category found"),
            @ApiResponse(
                    responseCode = "400",
                    description = "Malformed UUID parameter",
                    content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                            schema = @Schema(implementation = ProblemDetail.class))
            ),
            @ApiResponse(
                    responseCode = "404",
                    description = "Active category not found",
                    content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                            schema = @Schema(implementation = ProblemDetail.class))
            )
    })
    public ResponseEntity<CategoryResponse> getActiveCategoryById(
            @Parameter(description = "Category UUID", example = "550e8400-e29b-41d4-a716-446655440000")
            @PathVariable UUID id) {
        log.debug("GET /api/v1/categories/{}", id);
        return ResponseEntity.ok(categoryService.getActiveCategoryById(id));
    }

    // ── Catalog Management Writes (ROLE_MANAGER + ROLE_ADMIN) ─────────────────

    /**
     * Creates a new active catalog category.
     *
     * <p>Restricted to {@code ROLE_MANAGER} and {@code ROLE_ADMIN}. Auto-generates
     * {@code urlSlug} from {@code categoryName} when omitted or blank, and invalidates
     * the storefront {@code categories::all} cache after transaction commit.
     *
     * @param request validated category payload (compact constructor normalizes fields before validation)
     * @return {@code 201 Created} with a relative {@code Location} header and the created category body
     */
    @PostMapping("/categories")
    @PreAuthorize("hasAnyRole('MANAGER', 'ADMIN')")
    @SecurityRequirement(name = OpenApiConfig.BEARER_AUTH_SCHEME)
    @Operation(
            summary = "Create category",
            description = "Creates a new active category. Auto-generates urlSlug from categoryName when omitted. Requires ROLE_MANAGER or ROLE_ADMIN."
    )
    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "Category created"),
            @ApiResponse(
                    responseCode = "400",
                    description = "Validation failed or slug cannot be generated",
                    content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                            schema = @Schema(implementation = ProblemDetail.class))
            ),
            @ApiResponse(
                    responseCode = "401",
                    description = "Missing, expired, or blacklisted JWT",
                    content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                            schema = @Schema(implementation = ProblemDetail.class))
            ),
            @ApiResponse(
                    responseCode = "403",
                    description = "Requires ROLE_MANAGER or ROLE_ADMIN",
                    content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                            schema = @Schema(implementation = ProblemDetail.class))
            ),
            @ApiResponse(
                    responseCode = "409",
                    description = "Duplicate category name or URL slug",
                    content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                            schema = @Schema(implementation = ProblemDetail.class))
            )
    })
    public ResponseEntity<CategoryResponse> createCategory(
            @Valid @RequestBody CategoryRequest request) {
        log.debug("POST /api/v1/categories [name='{}']", request.categoryName());
        CategoryResponse created = categoryService.createCategory(request);
        // Relative URI per RFC 9110 avoids leaking internal host/port behind api-gateway
        URI location = URI.create(CATEGORIES_BASE_PATH + "/" + created.id());
        return ResponseEntity.created(location).body(created);
    }

    /**
     * Updates an existing category's editable metadata ({@code categoryName}, {@code urlSlug},
     * and {@code description}).
     *
     * <p>Restricted to {@code ROLE_MANAGER} and {@code ROLE_ADMIN}. Visibility ({@code active})
     * cannot be modified here—use the admin deactivate/reactivate endpoints instead.
     * Evicts old/new category caches and clears product caches if name or slug changes
     * so flattened {@code ProductResponse} metadata stays accurate.
     *
     * @param id      UUID of the category to update
     * @param request validated replacement metadata
     * @return {@code 200 OK} with the updated category
     */
    @PutMapping("/categories/{id}")
    @PreAuthorize("hasAnyRole('MANAGER', 'ADMIN')")
    @SecurityRequirement(name = OpenApiConfig.BEARER_AUTH_SCHEME)
    @Operation(
            summary = "Update category",
            description = "Updates name, slug, and description (excludes active state). Evicts category caches and clears product caches if name/slug changes. Requires ROLE_MANAGER or ROLE_ADMIN."
    )
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Category updated"),
            @ApiResponse(
                    responseCode = "400",
                    description = "Validation failed or malformed UUID",
                    content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                            schema = @Schema(implementation = ProblemDetail.class))
            ),
            @ApiResponse(
                    responseCode = "401",
                    description = "Missing, expired, or blacklisted JWT",
                    content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                            schema = @Schema(implementation = ProblemDetail.class))
            ),
            @ApiResponse(
                    responseCode = "403",
                    description = "Requires ROLE_MANAGER or ROLE_ADMIN",
                    content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                            schema = @Schema(implementation = ProblemDetail.class))
            ),
            @ApiResponse(
                    responseCode = "404",
                    description = "Category not found",
                    content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                            schema = @Schema(implementation = ProblemDetail.class))
            ),
            @ApiResponse(
                    responseCode = "409",
                    description = "Duplicate category name or URL slug",
                    content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                            schema = @Schema(implementation = ProblemDetail.class))
            )
    })
    public ResponseEntity<CategoryResponse> updateCategory(
            @Parameter(description = "Category UUID", example = "550e8400-e29b-41d4-a716-446655440000")
            @PathVariable UUID id,
            @Valid @RequestBody CategoryRequest request) {
        log.debug("PUT /api/v1/categories/{}", id);
        return ResponseEntity.ok(categoryService.updateCategory(id, request));
    }

    // ── Admin Reads & Lifecycle Operations (ROLE_ADMIN only) ──────────────────

    /**
     * Lists every category (both active and soft-hidden) sorted alphabetically for the admin console.
     *
     * <p>Restricted to {@code ROLE_ADMIN} at both the {@code SecurityConfig} filter chain
     * and method level ({@code @PreAuthorize}). Intentionally uncached so hidden categories
     * never leak into public Redis entries.
     *
     * @return {@code 200 OK} with all categories regardless of {@code active} state
     */
    @GetMapping("/admin/categories")
    @PreAuthorize("hasRole('ADMIN')")
    @SecurityRequirement(name = OpenApiConfig.BEARER_AUTH_SCHEME)
    @Operation(
            summary = "List all categories (admin)",
            description = "Returns both active and soft-hidden categories sorted alphabetically. Uncached. Requires ROLE_ADMIN."
    )
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "All categories returned"),
            @ApiResponse(
                    responseCode = "401",
                    description = "Missing, expired, or blacklisted JWT",
                    content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                            schema = @Schema(implementation = ProblemDetail.class))
            ),
            @ApiResponse(
                    responseCode = "403",
                    description = "Requires ROLE_ADMIN",
                    content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                            schema = @Schema(implementation = ProblemDetail.class))
            )
    })
    public ResponseEntity<List<CategoryResponse>> getAllCategories() {
        log.debug("GET /api/v1/admin/categories");
        return ResponseEntity.ok(categoryService.getAllCategories());
    }

    /**
     * Fetches any category by UUID regardless of whether it is active or soft-hidden.
     *
     * <p>Restricted to {@code ROLE_ADMIN} (filter chain + {@code @PreAuthorize}). Used by
     * admin edit screens to inspect or prepare reactivation of hidden categories.
     *
     * @param id category UUID
     * @return {@code 200 OK} with the category, or {@code 404} if no row exists with {@code id}
     */
    @GetMapping("/admin/categories/{id}")
    @PreAuthorize("hasRole('ADMIN')")
    @SecurityRequirement(name = OpenApiConfig.BEARER_AUTH_SCHEME)
    @Operation(
            summary = "Get any category by ID (admin)",
            description = "Fetches a category by UUID regardless of active state. Requires ROLE_ADMIN."
    )
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Category found"),
            @ApiResponse(
                    responseCode = "400",
                    description = "Malformed UUID parameter",
                    content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                            schema = @Schema(implementation = ProblemDetail.class))
            ),
            @ApiResponse(
                    responseCode = "401",
                    description = "Missing, expired, or blacklisted JWT",
                    content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                            schema = @Schema(implementation = ProblemDetail.class))
            ),
            @ApiResponse(
                    responseCode = "403",
                    description = "Requires ROLE_ADMIN",
                    content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                            schema = @Schema(implementation = ProblemDetail.class))
            ),
            @ApiResponse(
                    responseCode = "404",
                    description = "Category not found",
                    content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                            schema = @Schema(implementation = ProblemDetail.class))
            )
    })
    public ResponseEntity<CategoryResponse> getCategoryById(
            @Parameter(description = "Category UUID", example = "550e8400-e29b-41d4-a716-446655440000")
            @PathVariable UUID id) {
        log.debug("GET /api/v1/admin/categories/{}", id);
        return ResponseEntity.ok(categoryService.getCategoryById(id));
    }

    /**
     * Soft-hides a category ({@code active = false}) so it disappears from the storefront.
     *
     * <p>Restricted to {@code ROLE_ADMIN}. Uses {@code PATCH} rather than {@code DELETE}
     * because deactivation is reversible and returns the updated representation. Blocked
     * with {@code 409 Conflict} if active products still reference this category; idempotent
     * if already inactive.
     *
     * @param id UUID of the category to deactivate
     * @return {@code 200 OK} with the deactivated category state
     */
    @PatchMapping("/admin/categories/{id}/deactivate")
    @PreAuthorize("hasRole('ADMIN')")
    @SecurityRequirement(name = OpenApiConfig.BEARER_AUTH_SCHEME)
    @Operation(
            summary = "Deactivate category (soft-hide)",
            description = "Sets active=false after confirming no active products remain assigned. Idempotent. Requires ROLE_ADMIN."
    )
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Category deactivated (or already inactive)"),
            @ApiResponse(
                    responseCode = "400",
                    description = "Malformed UUID parameter",
                    content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                            schema = @Schema(implementation = ProblemDetail.class))
            ),
            @ApiResponse(
                    responseCode = "401",
                    description = "Missing, expired, or blacklisted JWT",
                    content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                            schema = @Schema(implementation = ProblemDetail.class))
            ),
            @ApiResponse(
                    responseCode = "403",
                    description = "Requires ROLE_ADMIN",
                    content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                            schema = @Schema(implementation = ProblemDetail.class))
            ),
            @ApiResponse(
                    responseCode = "404",
                    description = "Category not found",
                    content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                            schema = @Schema(implementation = ProblemDetail.class))
            ),
            @ApiResponse(
                    responseCode = "409",
                    description = "Active products are still assigned to this category",
                    content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                            schema = @Schema(implementation = ProblemDetail.class))
            )
    })
    public ResponseEntity<CategoryResponse> deactivateCategory(
            @Parameter(description = "Category UUID", example = "550e8400-e29b-41d4-a716-446655440000")
            @PathVariable UUID id) {
        log.debug("PATCH /api/v1/admin/categories/{}/deactivate", id);
        return ResponseEntity.ok(categoryService.deactivateCategory(id));
    }

    /**
     * Restores a soft-hidden category ({@code active = true}) to the public storefront.
     *
     * <p>Restricted to {@code ROLE_ADMIN}. Evicts category caches after transaction commit
     * so storefront navigation picks up the restored entry immediately. Idempotent if
     * already active.
     *
     * @param id UUID of the category to reactivate
     * @return {@code 200 OK} with the reactivated category state
     */
    @PatchMapping("/admin/categories/{id}/reactivate")
    @PreAuthorize("hasRole('ADMIN')")
    @SecurityRequirement(name = OpenApiConfig.BEARER_AUTH_SCHEME)
    @Operation(
            summary = "Reactivate category",
            description = "Restores a soft-hidden category (active=true). Idempotent. Requires ROLE_ADMIN."
    )
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Category reactivated (or already active)"),
            @ApiResponse(
                    responseCode = "400",
                    description = "Malformed UUID parameter",
                    content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                            schema = @Schema(implementation = ProblemDetail.class))
            ),
            @ApiResponse(
                    responseCode = "401",
                    description = "Missing, expired, or blacklisted JWT",
                    content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                            schema = @Schema(implementation = ProblemDetail.class))
            ),
            @ApiResponse(
                    responseCode = "403",
                    description = "Requires ROLE_ADMIN",
                    content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                            schema = @Schema(implementation = ProblemDetail.class))
            ),
            @ApiResponse(
                    responseCode = "404",
                    description = "Category not found",
                    content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                            schema = @Schema(implementation = ProblemDetail.class))
            )
    })
    public ResponseEntity<CategoryResponse> reactivateCategory(
            @Parameter(description = "Category UUID", example = "550e8400-e29b-41d4-a716-446655440000")
            @PathVariable UUID id) {
        log.debug("PATCH /api/v1/admin/categories/{}/reactivate", id);
        return ResponseEntity.ok(categoryService.reactivateCategory(id));
    }
}
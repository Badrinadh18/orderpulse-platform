package com.orderpulse.product_service.controller;

import com.orderpulse.product_service.config.OpenApiConfig;
import com.orderpulse.product_service.dto.response.PageResponse;
import com.orderpulse.product_service.dto.request.ProductCreateRequest;
import com.orderpulse.product_service.dto.response.ProductResponse;
import com.orderpulse.product_service.dto.request.ProductSearchCriteria;
import com.orderpulse.product_service.dto.request.ProductUpdateRequest;
import com.orderpulse.product_service.dto.request.StockUpdateRequest;
import com.orderpulse.product_service.service.ProductService;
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
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.util.UUID;

/**
 * REST controller exposing public storefront, catalog management, atomic inventory,
 * and admin product endpoints.
 *
 * <p>Route layout and RBAC align strictly with {@code SecurityConfig}:
 * <ul>
 *   <li>Public {@code GET /api/v1/products/**} — active products in active categories only</li>
 *   <li>Management {@code POST}/{@code PUT /api/v1/products/**} and {@code stock/increment}
 *       — {@code ROLE_MANAGER} or {@code ROLE_ADMIN}</li>
 *   <li>Inventory deduction {@code stock/decrement} — {@code ROLE_ADMIN} only</li>
 *   <li>Admin {@code /api/v1/admin/products/**} — {@code ROLE_ADMIN} only
 *       (defense in depth: URL rule + {@code @PreAuthorize})</li>
 * </ul>
 *
 * <p>Business validation, dynamic Specifications, transactions, Redis caching,
 * and {@code INFO}-level audit logs live inside {@code ProductServiceImpl}.
 * Class-level {@code produces} is omitted so {@code GlobalExceptionHandler} can return
 * {@code application/problem+json} on errors.
 */
@Slf4j
@RestController
@RequestMapping("/api/v1")
@RequiredArgsConstructor
@Tag(name = "Products", description = "Storefront search, product lookup, admin CRUD, and atomic stock updates")
public class ProductController {

    private static final String PRODUCTS_BASE_PATH = "/api/v1/products";

    private final ProductService productService;

    // ── Storefront Reads (Public GET, active = true only) ─────────────────────

    /**
     * Searches active catalog products using dynamic filters and validated pagination.
     *
     * <p>Public endpoint (no JWT required). Always forces {@code active = true} on both
     * the product and its parent category inside {@code ProductServiceImpl}.
     * {@code @ModelAttribute @ParameterObject} exposes each record field as a flat query
     * parameter in Swagger UI while triggering compact-constructor normalization before validation.
     *
     * @param criteria optional search filters (keyword, category, price range, inStockOnly)
     * @param pageable page index, size (clamped to 100 in service), and sort (allowlist + UUID tiebreaker)
     * @return {@code 200 OK} with the paginated {@link PageResponse}, or {@code 400} on invalid filters/sort
     */
    @GetMapping("/products")
    @SecurityRequirements()
    @Operation(
            summary = "Search active products",
            description = "Paginated catalog search supporting keyword, categoryId, categorySlug, minPrice, "
                    + "maxPrice, and inStockOnly filters. Returns only active products in active categories. "
                    + "Page size is capped at 100; allowed sort fields: availableQuantity, createdAt, id, "
                    + "productName, skuCode, unitPrice, updatedAt."
    )
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Paginated active products returned"),
            @ApiResponse(
                    responseCode = "400",
                    description = "Invalid filter parameter, minPrice > maxPrice, or disallowed sort field",
                    content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                            schema = @Schema(implementation = ProblemDetail.class))
            )
    })
    public ResponseEntity<PageResponse<ProductResponse>> searchActiveProducts(
            @Valid @ModelAttribute @ParameterObject ProductSearchCriteria criteria,
            @ParameterObject @PageableDefault(size = 20, sort = "createdAt", direction = Sort.Direction.DESC)
            Pageable pageable) {
        log.debug("GET /api/v1/products [criteria={}, pageable={}]", criteria, pageable);
        return ResponseEntity.ok(productService.searchActiveProducts(criteria, pageable));
    }

    /**
     * Fetches a single active product by its SKU code for storefront or barcode lookups.
     *
     * <p>Public endpoint (no JWT required). Accepts lowercase or padded input because
     * {@code ProductServiceImpl} normalizes to uppercase before querying and caching in
     * Redis under {@code product-by-sku} (10-minute TTL). Soft-deleted products or products
     * under inactive categories return {@code 404}.
     *
     * @param skuCode non-blank SKU code (2–64 characters); validated directly via {@code HandlerMethodValidationException}
     * @return {@code 200 OK} with the active product, {@code 400} on invalid format, or {@code 404} if not found
     */
    @GetMapping("/products/sku/{skuCode}")
    @SecurityRequirements()
    @Operation(
            summary = "Get active product by SKU",
            description = "Fetches a single active product by SKU code (case-insensitive; normalized to uppercase "
                    + "in service, cached 10 min)."
    )
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Active product found"),
            @ApiResponse(
                    responseCode = "400",
                    description = "Invalid SKU format",
                    content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                            schema = @Schema(implementation = ProblemDetail.class))
            ),
            @ApiResponse(
                    responseCode = "404",
                    description = "Active product not found",
                    content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                            schema = @Schema(implementation = ProblemDetail.class))
            )
    })
    public ResponseEntity<ProductResponse> getActiveProductBySku(
            @Parameter(description = "Product SKU code (normalized to uppercase)", example = "ELEC-WH-1000XM5")
            @PathVariable
            @NotBlank(message = "SKU code is required")
            @Size(min = 2, max = 64, message = "SKU code must be between 2 and 64 characters")
            String skuCode) {
        log.debug("GET /api/v1/products/sku/{}", skuCode);
        return ResponseEntity.ok(productService.getActiveProductBySku(skuCode));
    }

    /**
     * Fetches a single active product by UUID for storefront detail pages.
     *
     * <p>Public endpoint (no JWT required). Cached in Redis under {@code product-by-id}
     * (10-minute TTL). Returns {@code 404} if the product is missing, soft-deleted, or
     * assigned to an inactive category.
     *
     * @param id product UUID; malformed UUIDs map to {@code 400} via {@code GlobalExceptionHandler}
     * @return {@code 200 OK} with the active product, or {@code 404} if unavailable
     */
    @GetMapping("/products/{id}")
    @SecurityRequirements()
    @Operation(
            summary = "Get active product by ID",
            description = "Fetches a single active product by UUID for storefront detail pages (cached 10 min)."
    )
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Active product found"),
            @ApiResponse(
                    responseCode = "400",
                    description = "Malformed UUID parameter",
                    content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                            schema = @Schema(implementation = ProblemDetail.class))
            ),
            @ApiResponse(
                    responseCode = "404",
                    description = "Active product not found",
                    content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                            schema = @Schema(implementation = ProblemDetail.class))
            )
    })
    public ResponseEntity<ProductResponse> getActiveProductById(
            @Parameter(description = "Product UUID", example = "a3f1c2d4-8b9e-4c10-9f2a-7e6d5c4b3a21")
            @PathVariable UUID id) {
        log.debug("GET /api/v1/products/{}", id);
        return ResponseEntity.ok(productService.getActiveProductById(id));
    }

    // ── Catalog Management Writes (ROLE_MANAGER + ROLE_ADMIN) ─────────────────

    /**
     * Creates a new active product assigned to an existing active parent category.
     *
     * <p>Restricted to {@code ROLE_MANAGER} and {@code ROLE_ADMIN}. Rejects duplicate SKUs
     * and soft-hidden target categories with {@code 409 Conflict}.
     *
     * @param request validated creation payload (includes initial {@code availableQuantity})
     * @return {@code 201 Created} with a relative {@code Location} header and the created product
     */
    @PostMapping("/products")
    @PreAuthorize("hasAnyRole('MANAGER', 'ADMIN')")
    @SecurityRequirement(name = OpenApiConfig.BEARER_AUTH_SCHEME)
    @Operation(
            summary = "Create product",
            description = "Creates a new active product in an existing active category. Requires ROLE_MANAGER or ROLE_ADMIN."
    )
    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "Product created"),
            @ApiResponse(
                    responseCode = "400",
                    description = "Validation failed",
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
                    description = "Target category not found",
                    content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                            schema = @Schema(implementation = ProblemDetail.class))
            ),
            @ApiResponse(
                    responseCode = "409",
                    description = "Duplicate SKU code or target category is inactive",
                    content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                            schema = @Schema(implementation = ProblemDetail.class))
            )
    })
    public ResponseEntity<ProductResponse> createProduct(
            @Valid @RequestBody ProductCreateRequest request) {
        log.debug("POST /api/v1/products [sku='{}', categoryId={}]",
                request.skuCode(), request.categoryId());
        ProductResponse created = productService.createProduct(request);
        // Relative URI per RFC 9110 avoids leaking internal host/port behind api-gateway
        URI location = URI.create(PRODUCTS_BASE_PATH + "/" + created.id());
        return ResponseEntity.created(location).body(created);
    }

    /**
     * Replaces editable catalog metadata for an existing product.
     *
     * <p>Restricted to {@code ROLE_MANAGER} and {@code ROLE_ADMIN}. Intentionally excludes
     * {@code availableQuantity} (to prevent lost-update stock races) and {@code active}
     * status. Evicts {@code product-by-id} plus both old and new SKU keys if {@code skuCode}
     * changed.
     *
     * @param id      UUID of the product to update
     * @param request validated replacement metadata
     * @return {@code 200 OK} with the updated product
     */
    @PutMapping("/products/{id}")
    @PreAuthorize("hasAnyRole('MANAGER', 'ADMIN')")
    @SecurityRequirement(name = OpenApiConfig.BEARER_AUTH_SCHEME)
    @Operation(
            summary = "Update product metadata",
            description = "Replaces editable product fields without modifying stock or active status. "
                    + "Evicts product-by-id and old/new SKU cache entries. Requires ROLE_MANAGER or ROLE_ADMIN."
    )
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Product updated"),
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
                    description = "Product or target category not found",
                    content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                            schema = @Schema(implementation = ProblemDetail.class))
            ),
            @ApiResponse(
                    responseCode = "409",
                    description = "Duplicate SKU code or moving active product to an inactive category",
                    content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                            schema = @Schema(implementation = ProblemDetail.class))
            )
    })
    public ResponseEntity<ProductResponse> updateProduct(
            @Parameter(description = "Product UUID", example = "a3f1c2d4-8b9e-4c10-9f2a-7e6d5c4b3a21")
            @PathVariable UUID id,
            @Valid @RequestBody ProductUpdateRequest request) {
        log.debug("PUT /api/v1/products/{} [sku='{}']", id, request.skuCode());
        return ResponseEntity.ok(productService.updateProduct(id, request));
    }

    // ── Atomic Inventory Operations ───────────────────────────────────────────

    /**
     * Atomically adds stock units to a product (warehouse restock or order cancellation).
     *
     * <p>Restricted to {@code ROLE_MANAGER} and {@code ROLE_ADMIN}. Intentionally allows
     * restocking soft-deleted products so cancelled orders for discontinued items still
     * reconcile inventory accurately. Evicts both product caches after commit.
     *
     * @param id      UUID of the product to restock
     * @param request positive unit delta (1–100,000) and optional audit reason
     * @return {@code 200 OK} with the refreshed post-increment product snapshot
     */
    @PatchMapping("/products/{id}/stock/increment")
    @PreAuthorize("hasAnyRole('MANAGER', 'ADMIN')")
    @SecurityRequirement(name = OpenApiConfig.BEARER_AUTH_SCHEME)
    @Operation(
            summary = "Increment product stock",
            description = "Atomically adds stock (warehouse restock or order cancellation). Permits restocking "
                    + "soft-deleted products and evicts product caches. Requires ROLE_MANAGER or ROLE_ADMIN."
    )
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Stock incremented"),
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
                    description = "Product not found",
                    content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                            schema = @Schema(implementation = ProblemDetail.class))
            )
    })
    public ResponseEntity<ProductResponse> incrementStock(
            @Parameter(description = "Product UUID", example = "a3f1c2d4-8b9e-4c10-9f2a-7e6d5c4b3a21")
            @PathVariable UUID id,
            @Valid @RequestBody StockUpdateRequest request) {
        log.debug("PATCH /api/v1/products/{}/stock/increment [qty={}]", id, request.quantity());
        return ResponseEntity.ok(productService.incrementStock(id, request));
    }

    /**
     * Atomically deducts stock units from an active product using a conditional SQL {@code UPDATE}.
     *
     * <p>Restricted strictly to {@code ROLE_ADMIN} (e.g., admin adjustments or internal
     * {@code order-service} calls using a system token). When zero rows update, the service
     * classifies the failure into {@code 404} (missing), {@code 409 RESOURCE_CONFLICT}
     * (inactive), or {@code 409 INSUFFICIENT_STOCK} (shortfall with structured quantity fields).
     * Evicts both product caches after commit.
     *
     * @param id      UUID of the product to decrement
     * @param request positive unit delta (1–100,000) and optional audit reason
     * @return {@code 200 OK} with the refreshed post-decrement product snapshot
     */
    @PatchMapping("/products/{id}/stock/decrement")
    @PreAuthorize("hasRole('ADMIN')")
    @SecurityRequirement(name = OpenApiConfig.BEARER_AUTH_SCHEME)
    @Operation(
            summary = "Decrement product stock",
            description = "Atomically deducts stock via conditional SQL UPDATE (active=true and availableQuantity >= quantity). "
                    + "Evicts product caches. Requires ROLE_ADMIN."
    )
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Stock decremented"),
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
                    description = "Requires ROLE_ADMIN",
                    content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                            schema = @Schema(implementation = ProblemDetail.class))
            ),
            @ApiResponse(
                    responseCode = "404",
                    description = "Product not found",
                    content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                            schema = @Schema(implementation = ProblemDetail.class))
            ),
            @ApiResponse(
                    responseCode = "409",
                    description = "Insufficient stock (errorCode=INSUFFICIENT_STOCK) or product is inactive",
                    content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                            schema = @Schema(implementation = ProblemDetail.class))
            )
    })
    public ResponseEntity<ProductResponse> decrementStock(
            @Parameter(description = "Product UUID", example = "a3f1c2d4-8b9e-4c10-9f2a-7e6d5c4b3a21")
            @PathVariable UUID id,
            @Valid @RequestBody StockUpdateRequest request) {
        log.debug("PATCH /api/v1/products/{}/stock/decrement [qty={}]", id, request.quantity());
        return ResponseEntity.ok(productService.decrementStock(id, request));
    }

    // ── Admin Reads & Lifecycle Operations (ROLE_ADMIN only) ──────────────────

    /**
     * Searches products across all visibility states for the admin console.
     *
     * <p>Restricted to {@code ROLE_ADMIN} (filter chain + {@code @PreAuthorize}). Keeping
     * {@code active} outside {@link ProductSearchCriteria} ensures public storefront docs
     * never expose soft-deleted filtering.
     *
     * @param criteria optional search filters (keyword, category, price range, inStockOnly)
     * @param active   optional visibility flag ({@code null} = all, {@code true} = active, {@code false} = inactive)
     * @param pageable page index, size (clamped to 100 in service), and sort (allowlist + UUID tiebreaker)
     * @return {@code 200 OK} with the paginated {@link PageResponse}, or {@code 400} on invalid filters/sort
     */
    @GetMapping("/admin/products")
    @PreAuthorize("hasRole('ADMIN')")
    @SecurityRequirement(name = OpenApiConfig.BEARER_AUTH_SCHEME)
    @Operation(
            summary = "Search all products (admin)",
            description = "Paginated search across both active and soft-deleted products. Omit 'active' to return all. "
                    + "Requires ROLE_ADMIN."
    )
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Paginated product list returned"),
            @ApiResponse(
                    responseCode = "400",
                    description = "Invalid filter parameter, minPrice > maxPrice, or disallowed sort field",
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
            )
    })
    public ResponseEntity<PageResponse<ProductResponse>> searchAllProducts(
            @Valid @ModelAttribute @ParameterObject ProductSearchCriteria criteria,
            @Parameter(description = "Optional visibility filter (omit for all, true for active, false for inactive)",
                    example = "false")
            @RequestParam(required = false) Boolean active,
            @ParameterObject @PageableDefault(size = 20, sort = "createdAt", direction = Sort.Direction.DESC)
            Pageable pageable) {
        log.debug("GET /api/v1/admin/products [active={}, criteria={}, pageable={}]",
                active, criteria, pageable);
        return ResponseEntity.ok(productService.searchAllProducts(criteria, active, pageable));
    }

    /**
     * Fetches any product by UUID regardless of its {@code active} state.
     *
     * <p>Restricted to {@code ROLE_ADMIN} (filter chain + {@code @PreAuthorize}).
     * Intentionally uncached so soft-deleted records never populate storefront Redis keys.
     *
     * @param id product UUID
     * @return {@code 200 OK} with the product, or {@code 404} if no row exists with {@code id}
     */
    @GetMapping("/admin/products/{id}")
    @PreAuthorize("hasRole('ADMIN')")
    @SecurityRequirement(name = OpenApiConfig.BEARER_AUTH_SCHEME)
    @Operation(
            summary = "Get any product by ID (admin)",
            description = "Fetches a product by UUID regardless of active state. Uncached. Requires ROLE_ADMIN."
    )
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Product found"),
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
                    description = "Product not found",
                    content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                            schema = @Schema(implementation = ProblemDetail.class))
            )
    })
    public ResponseEntity<ProductResponse> getProductById(
            @Parameter(description = "Product UUID", example = "a3f1c2d4-8b9e-4c10-9f2a-7e6d5c4b3a21")
            @PathVariable UUID id) {
        log.debug("GET /api/v1/admin/products/{}", id);
        return ResponseEntity.ok(productService.getProductById(id));
    }

    /**
     * Soft-deletes a product ({@code active = false}) so it is hidden from the storefront.
     *
     * <p>Restricted to {@code ROLE_ADMIN}. Uses {@code PATCH} rather than {@code DELETE}
     * because the transition is reversible and returns the updated state. Evicts
     * {@code product-by-id} and {@code product-by-sku} after commit; idempotent if already inactive.
     *
     * @param id UUID of the product to deactivate
     * @return {@code 200 OK} with the deactivated product state
     */
    @PatchMapping("/admin/products/{id}/deactivate")
    @PreAuthorize("hasRole('ADMIN')")
    @SecurityRequirement(name = OpenApiConfig.BEARER_AUTH_SCHEME)
    @Operation(
            summary = "Deactivate product (soft-delete)",
            description = "Sets active=false and evicts product Redis cache entries. Idempotent. Requires ROLE_ADMIN."
    )
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Product deactivated (or already inactive)"),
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
                    description = "Product not found",
                    content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                            schema = @Schema(implementation = ProblemDetail.class))
            )
    })
    public ResponseEntity<ProductResponse> deactivateProduct(
            @Parameter(description = "Product UUID", example = "a3f1c2d4-8b9e-4c10-9f2a-7e6d5c4b3a21")
            @PathVariable UUID id) {
        log.debug("PATCH /api/v1/admin/products/{}/deactivate", id);
        return ResponseEntity.ok(productService.deactivateProduct(id));
    }

    /**
     * Restores a soft-deleted product ({@code active = true}) to the public storefront.
     *
     * <p>Restricted to {@code ROLE_ADMIN}. Rejects reactivation with {@code 409 Conflict}
     * if the parent category is still soft-hidden (enforcing the category-product invariant
     * symmetrically with {@code CategoryServiceImpl.deactivateCategory}). Evicts product
     * caches after commit; idempotent if already active.
     *
     * @param id UUID of the product to reactivate
     * @return {@code 200 OK} with the reactivated product state
     */
    @PatchMapping("/admin/products/{id}/reactivate")
    @PreAuthorize("hasRole('ADMIN')")
    @SecurityRequirement(name = OpenApiConfig.BEARER_AUTH_SCHEME)
    @Operation(
            summary = "Reactivate product",
            description = "Restores a soft-deleted product (active=true) after confirming its parent category is active. "
                    + "Idempotent. Requires ROLE_ADMIN."
    )
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Product reactivated (or already active)"),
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
                    description = "Product not found",
                    content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                            schema = @Schema(implementation = ProblemDetail.class))
            ),
            @ApiResponse(
                    responseCode = "409",
                    description = "Parent category is inactive",
                    content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                            schema = @Schema(implementation = ProblemDetail.class))
            )
    })
    public ResponseEntity<ProductResponse> reactivateProduct(
            @Parameter(description = "Product UUID", example = "a3f1c2d4-8b9e-4c10-9f2a-7e6d5c4b3a21")
            @PathVariable UUID id) {
        log.debug("PATCH /api/v1/admin/products/{}/reactivate", id);
        return ResponseEntity.ok(productService.reactivateProduct(id));
    }
}
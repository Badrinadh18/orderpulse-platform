package com.orderpulse.product_service.service;

import com.orderpulse.product_service.dto.response.PageResponse;
import com.orderpulse.product_service.dto.request.ProductCreateRequest;
import com.orderpulse.product_service.dto.response.ProductResponse;
import com.orderpulse.product_service.dto.request.ProductSearchCriteria;
import com.orderpulse.product_service.dto.request.ProductUpdateRequest;
import com.orderpulse.product_service.dto.request.StockUpdateRequest;
import org.springframework.data.domain.Pageable;

import java.util.UUID;

/**
 * Service contract coordinating catalog product reads, dynamic searches, CRUD lifecycle
 * rules, atomic inventory mutations, and Redis cache boundaries for {@code product-service}.
 *
 * <p>Separates public storefront operations (strictly {@code active = true}) from admin
 * operations (active and soft-deleted records) so {@code SecurityConfig} and controller
 * {@code @PreAuthorize} rules stay cleanly isolated and hidden items never leak into Redis.
 *
 * <p>Transaction boundaries ({@code @Transactional}) and caching annotations
 * ({@code @Cacheable}) live strictly on {@code ProductServiceImpl}.
 */
public interface ProductService {

    // ── Storefront Reads (public GET, active = true only) ─────────────────────

    /**
     * Searches active catalog products using dynamic filters ({@code keyword}, category,
     * price range, stock availability) and validated pagination/sorting.
     *
     * <p>Always enforces {@code active = true} regardless of caller input.
     *
     * @throws IllegalArgumentException if {@code minPrice > maxPrice} or sort field is disallowed
     */
    PageResponse<ProductResponse> searchActiveProducts(ProductSearchCriteria criteria,
                                                       Pageable pageable);

    /**
     * Looks up a single active product by UUID for storefront detail pages.
     *
     * <p>Cached in {@code RedisConfig.CACHE_PRODUCT_BY_ID} (10-minute TTL).
     *
     * @throws com.orderpulse.common.exception.ResourceNotFoundException if missing or soft-deleted
     */
    ProductResponse getActiveProductById(UUID id);

    /**
     * Looks up a single active product by SKU code (normalized to uppercase before querying).
     *
     * <p>Cached in {@code RedisConfig.CACHE_PRODUCT_BY_SKU} (10-minute TTL).
     *
     * @throws com.orderpulse.common.exception.ResourceNotFoundException if missing or soft-deleted
     * @throws IllegalArgumentException if {@code skuCode} is blank
     */
    ProductResponse getActiveProductBySku(String skuCode);

    // ── Admin Reads (ROLE_ADMIN only; includes soft-deleted products) ─────────

    /**
     * Searches catalog products across all visibility states for the admin console.
     *
     * @param active optional visibility filter ({@code null} = all, {@code true} = active,
     *               {@code false} = soft-deleted)
     * @throws IllegalArgumentException if {@code minPrice > maxPrice} or sort field is disallowed
     */
    PageResponse<ProductResponse> searchAllProducts(ProductSearchCriteria criteria,
                                                    Boolean active,
                                                    Pageable pageable);

    /**
     * Looks up any product by UUID regardless of its {@code active} flag.
     * Intentionally uncached so soft-deleted records never enter storefront Redis keys.
     *
     * @throws com.orderpulse.common.exception.ResourceNotFoundException if no product exists with {@code id}
     */
    ProductResponse getProductById(UUID id);

    // ── Catalog Management Writes (ROLE_MANAGER + ROLE_ADMIN) ─────────────────

    /**
     * Creates a new active product assigned to an existing active category.
     *
     * @throws com.orderpulse.common.exception.DuplicateResourceException if {@code skuCode} already exists
     * @throws com.orderpulse.common.exception.ResourceNotFoundException if {@code categoryId} does not exist
     * @throws IllegalStateException if the target category is soft-hidden ({@code 409 Conflict})
     */
    ProductResponse createProduct(ProductCreateRequest request);

    /**
     * Replaces editable catalog metadata on an existing product without modifying stock
     * or {@code active} status. Excludes {@code id} from SKU uniqueness checks and evicts
     * both old and new SKU cache entries if {@code skuCode} changed.
     *
     * @throws com.orderpulse.common.exception.ResourceNotFoundException if product or target category is missing
     * @throws com.orderpulse.common.exception.DuplicateResourceException if {@code skuCode} collides with another row
     * @throws IllegalStateException if assigning an active product to a soft-hidden category ({@code 409 Conflict})
     */
    ProductResponse updateProduct(UUID id, ProductUpdateRequest request);

    // ── Lifecycle Operations (ROLE_ADMIN only) ────────────────────────────────

    /**
     * Soft-deletes a product ({@code active = false}) and evicts its Redis cache entries.
     * Idempotent when called on an already inactive product.
     *
     * @throws com.orderpulse.common.exception.ResourceNotFoundException if no product exists with {@code id}
     */
    ProductResponse deactivateProduct(UUID id);

    /**
     * Restores a soft-deleted product ({@code active = true}) after verifying its parent
     * category is still active. Idempotent when called on an already active product.
     *
     * @throws com.orderpulse.common.exception.ResourceNotFoundException if no product exists with {@code id}
     * @throws IllegalStateException if the parent category is soft-hidden ({@code 409 Conflict})
     */
    ProductResponse reactivateProduct(UUID id);

    // ── Atomic Inventory Operations ───────────────────────────────────────────

    /**
     * Atomically deducts stock for an active product using a conditional SQL {@code UPDATE}
     * ({@code available_quantity >= quantity}). Restricted to {@code ROLE_ADMIN}.
     *
     * <p>Evicts {@code product-by-id} and {@code product-by-sku} after commit so cached
     * {@code availableQuantity} and {@code inStock} values never stay stale.
     *
     * @throws com.orderpulse.common.exception.ResourceNotFoundException if no product exists with {@code id}
     * @throws IllegalStateException if the product is soft-deleted ({@code 409 Conflict})
     * @throws com.orderpulse.product_service.exception.InsufficientStockException if available stock is below requested quantity
     */
    ProductResponse decrementStock(UUID id, StockUpdateRequest request);

    /**
     * Atomically restores or adds stock (warehouse restock or order cancellation).
     * Allowed for {@code ROLE_MANAGER} and {@code ROLE_ADMIN}.
     *
     * <p>Intentionally permits restocking soft-deleted products so cancelled orders for
     * discontinued items reconcile cleanly. Evicts both product caches after commit.
     *
     * @throws com.orderpulse.common.exception.ResourceNotFoundException if no product exists with {@code id}
     */
    ProductResponse incrementStock(UUID id, StockUpdateRequest request);
}
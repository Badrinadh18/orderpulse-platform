package com.orderpulse.product_service.service.impl;

import com.orderpulse.common.exception.DuplicateResourceException;
import com.orderpulse.common.exception.ResourceNotFoundException;
import com.orderpulse.product_service.config.RedisConfig;
import com.orderpulse.product_service.dto.response.PageResponse;
import com.orderpulse.product_service.dto.request.ProductCreateRequest;
import com.orderpulse.product_service.dto.response.ProductResponse;
import com.orderpulse.product_service.dto.request.ProductSearchCriteria;
import com.orderpulse.product_service.dto.request.ProductUpdateRequest;
import com.orderpulse.product_service.dto.request.StockUpdateRequest;
import com.orderpulse.product_service.entity.Category;
import com.orderpulse.product_service.entity.Product;
import com.orderpulse.product_service.exception.InsufficientStockException;
import com.orderpulse.product_service.repository.CategoryRepository;
import com.orderpulse.product_service.repository.ProductRepository;
import com.orderpulse.product_service.repository.ProductSpecification;
import com.orderpulse.product_service.service.ProductService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * Default implementation of {@link ProductService} coordinating dynamic catalog search,
 * category-product lifecycle invariants, atomic SQL stock updates, and Redis cache eviction.
 *
 * <p>Class-level {@code @Transactional(readOnly = true)} optimizes read queries and disables
 * Hibernate dirty-checking snapshots; write and stock methods opt into read-write transactions.
 * Programmatic cache evictions flow through {@link RedisConfig}'s {@code transactionAware()}
 * {@link CacheManager} so Redis mutations execute only after PostgreSQL commits.
 */
@Slf4j
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class ProductServiceImpl implements ProductService {

    // Overrides Spring Boot 4's high default max-page-size (2000) to protect DB/heap memory
    private static final int DEFAULT_PAGE_SIZE = 20;
    private static final int MAX_PAGE_SIZE = 100;

    // Deterministic newest-first ordering with unique UUID tiebreaker
    private static final Sort DEFAULT_SORT = Sort.by(
            Sort.Order.desc("createdAt"),
            Sort.Order.asc("id")
    );

    // Explicit sort-property allowlist matching Product entity fields (blocks arbitrary property probing)
    private static final Set<String> ALLOWED_SORT_FIELDS = Set.of(
            "availableQuantity",
            "createdAt",
            "id",
            "productName",
            "skuCode",
            "unitPrice",
            "updatedAt"
    );
    private static final String ALLOWED_SORT_FIELDS_TEXT =
            "availableQuantity, createdAt, id, productName, skuCode, unitPrice, updatedAt";

    private final ProductRepository productRepository;
    private final CategoryRepository categoryRepository;
    private final CacheManager cacheManager;

    // ── Storefront Reads (public GET, active = true only) ─────────────────────

    /**
     * Executes dynamic multi-filter search restricted strictly to active products
     * belonging to active categories (enforced inside {@link ProductSpecification}).
     */
    @Override
    public PageResponse<ProductResponse> searchActiveProducts(ProductSearchCriteria criteria,
                                                              Pageable pageable) {
        return executeSearch(criteria, Boolean.TRUE, pageable, "storefront");
    }

    /**
     * Loads a single active product by UUID (cached in {@code product-by-id}, 10-minute TTL).
     * Defensively verifies parent category visibility in addition to {@code product.active}.
     */
    @Override
    @Cacheable(cacheNames = RedisConfig.CACHE_PRODUCT_BY_ID, key = "#id")
    public ProductResponse getActiveProductById(UUID id) {
        log.debug("Cache miss: fetching active product by id={}", id);

        Product product = productRepository.findByIdAndActiveTrue(id)
                .filter(p -> p.getCategory().isActive())
                .orElseThrow(() -> new ResourceNotFoundException(
                        "Active product not found with id: " + id));

        return ProductResponse.from(product);
    }

    /**
     * Loads a single active product by uppercase SKU (cached in {@code product-by-sku}, 10-minute TTL).
     * SpEL key normalization ensures mixed-case or padded inputs share a single Redis entry.
     */
    @Override
    @Cacheable(
            cacheNames = RedisConfig.CACHE_PRODUCT_BY_SKU,
            key = "#skuCode == null ? '' : #skuCode.strip().toUpperCase(T(java.util.Locale).ROOT)"
    )
    public ProductResponse getActiveProductBySku(String skuCode) {
        String normalizedSku = normalizeRequiredSku(skuCode);
        log.debug("Cache miss: fetching active product by sku='{}'", normalizedSku);

        Product product = productRepository.findBySkuCodeAndActiveTrue(normalizedSku)
                .filter(p -> p.getCategory().isActive())
                .orElseThrow(() -> new ResourceNotFoundException(
                        "Active product not found with SKU: " + normalizedSku));

        return ProductResponse.from(product);
    }

    // ── Admin Reads (ROLE_ADMIN only; includes soft-deleted products) ─────────

    /**
     * Executes dynamic multi-filter search across all visibility states for the admin console.
     * {@code active == null} returns both active and soft-deleted rows.
     */
    @Override
    public PageResponse<ProductResponse> searchAllProducts(ProductSearchCriteria criteria,
                                                           Boolean active,
                                                           Pageable pageable) {
        return executeSearch(criteria, active, pageable, "admin");
    }

    /**
     * Loads any product by UUID regardless of {@code active} flag.
     * Intentionally uncached so soft-deleted rows never leak into storefront Redis keys.
     */
    @Override
    public ProductResponse getProductById(UUID id) {
        log.debug("Admin lookup for product id={}", id);
        return ProductResponse.from(findProductOrThrow(id));
    }

    // ── Catalog Management Writes (ROLE_MANAGER + ROLE_ADMIN) ─────────────────

    /**
     * Creates a new active product assigned to an existing active category.
     * Pre-checks SKU uniqueness for clean 409 responses; PostgreSQL's unique index remains
     * the final concurrency guard handled by {@code GlobalExceptionHandler}.
     */
    @Override
    @Transactional
    public ProductResponse createProduct(ProductCreateRequest request) {
        String skuCode = normalizeRequiredSku(request.skuCode());
        if (productRepository.existsBySkuCode(skuCode)) {
            throw new DuplicateResourceException("Product SKU already exists: " + skuCode);
        }

        Category category = findActiveCategoryOrThrow(request.categoryId());

        Product product = Product.builder()
                .skuCode(skuCode)
                .productName(request.productName())
                .description(request.description())
                .unitPrice(request.unitPrice())
                .availableQuantity(request.availableQuantity())
                .category(category)
                .primaryImageUrl(request.primaryImageUrl())
                .active(true)
                .build();

        // Flush immediately so DB-generated UUID and timestamps are populated on the DTO
        Product saved = productRepository.saveAndFlush(product);

        log.info("Product created [id={}, sku='{}', categoryId={}, price={}, initialStock={}, actor='{}']",
                saved.getId(),
                saved.getSkuCode(),
                category.getId(),
                saved.getUnitPrice(),
                saved.getAvailableQuantity(),
                currentActor());

        return ProductResponse.from(saved);
    }

    /**
     * Replaces editable catalog metadata without touching {@code availableQuantity} or {@code active}.
     * Evicts {@code product-by-id} plus both old and new SKU entries if {@code skuCode} changed.
     */
    @Override
    @Transactional
    public ProductResponse updateProduct(UUID id, ProductUpdateRequest request) {
        Product existing = findProductOrThrow(id);

        String oldSku = existing.getSkuCode();
        String newSku = normalizeRequiredSku(request.skuCode());
        UUID oldCategoryId = existing.getCategory().getId();

        if (productRepository.existsBySkuCodeAndIdNot(newSku, id)) {
            throw new DuplicateResourceException("Product SKU already exists: " + newSku);
        }

        // Skip extra category SELECT when parent category is unchanged
        Category targetCategory = resolveTargetCategory(existing, request.categoryId());

        existing.setSkuCode(newSku);
        existing.setProductName(request.productName());
        existing.setDescription(request.description());
        existing.setUnitPrice(request.unitPrice());
        existing.setCategory(targetCategory);
        existing.setPrimaryImageUrl(request.primaryImageUrl());

        // Flush so @UpdateTimestamp populates fresh updatedAt in the returned DTO
        Product updated = productRepository.saveAndFlush(existing);

        boolean skuChanged = !oldSku.equals(newSku);
        evictProductCaches(updated.getId(), oldSku, skuChanged ? newSku : null);

        log.info("Product updated [id={}, oldSku='{}', newSku='{}', oldCategoryId={}, newCategoryId={}, "
                        + "price={}, skuChanged={}, actor='{}']",
                updated.getId(),
                oldSku,
                newSku,
                oldCategoryId,
                targetCategory.getId(),
                updated.getUnitPrice(),
                skuChanged,
                currentActor());

        return ProductResponse.from(updated);
    }

    // ── Lifecycle Operations (ROLE_ADMIN only) ────────────────────────────────

    /**
     * Soft-deletes a product ({@code active = false}) and evicts its Redis entries.
     * Idempotent when called on an already inactive product.
     */
    @Override
    @Transactional
    public ProductResponse deactivateProduct(UUID id) {
        Product product = findProductOrThrow(id);

        if (!product.isActive()) {
            log.debug("Product deactivate no-op: already inactive [id={}, sku='{}', actor='{}']",
                    id, product.getSkuCode(), currentActor());
            return ProductResponse.from(product);
        }

        product.setActive(false);
        Product updated = productRepository.saveAndFlush(product);

        evictProductCaches(updated.getId(), updated.getSkuCode(), null);

        log.info("Product deactivated [id={}, sku='{}', actor='{}']",
                updated.getId(), updated.getSkuCode(), currentActor());

        return ProductResponse.from(updated);
    }

    /**
     * Restores a soft-deleted product after verifying its parent category is active.
     * Mirrors {@code CategoryServiceImpl.deactivateCategory}'s invariant in reverse.
     * Idempotent when called on an already active product.
     */
    @Override
    @Transactional
    public ProductResponse reactivateProduct(UUID id) {
        Product product = findProductOrThrow(id);

        if (product.isActive()) {
            log.debug("Product reactivate no-op: already active [id={}, sku='{}', actor='{}']",
                    id, product.getSkuCode(), currentActor());
            return ProductResponse.from(product);
        }

        Category category = product.getCategory();
        if (!category.isActive()) {
            log.warn("Blocked product reactivation: parent category is inactive [productId={}, sku='{}', "
                            + "categoryId={}, categoryName='{}', actor='{}']",
                    id, product.getSkuCode(), category.getId(), category.getCategoryName(), currentActor());
            throw new IllegalStateException(
                    "Cannot reactivate product '" + product.getSkuCode()
                            + "' because its category '" + category.getCategoryName() + "' is inactive.");
        }

        product.setActive(true);
        Product updated = productRepository.saveAndFlush(product);

        evictProductCaches(updated.getId(), updated.getSkuCode(), null);

        log.info("Product reactivated [id={}, sku='{}', actor='{}']",
                updated.getId(), updated.getSkuCode(), currentActor());

        return ProductResponse.from(updated);
    }

    // ── Atomic Inventory Operations ───────────────────────────────────────────

    /**
     * Atomically decrements stock using a conditional SQL {@code UPDATE}
     * ({@code active = true AND available_quantity >= quantity}). Restricted to {@code ROLE_ADMIN}.
     *
     * <p>When PostgreSQL reports {@code 0} updated rows, a follow-up lookup classifies
     * the exact failure ({@code 404} missing, {@code 409} inactive, or {@code 409} insufficient stock).
     */
    @Override
    @Transactional
    public ProductResponse decrementStock(UUID id, StockUpdateRequest request) {
        int quantity = request.quantity();
        String reason = formatReason(request.reason());

        // Atomic UPDATE with clearAutomatically=true + flushAutomatically=true
        int updatedRows = productRepository.decrementStock(id, quantity, Instant.now());

        if (updatedRows == 0) {
            Product existing = findProductOrThrow(id);
            if (!existing.isActive()) {
                log.warn("Blocked stock decrement on inactive product [id={}, sku='{}', qty={}, "
                                + "reason='{}', actor='{}']",
                        id, existing.getSkuCode(), quantity, reason, currentActor());
                throw new IllegalStateException(
                        "Cannot decrement stock for inactive product '" + existing.getSkuCode()
                                + "' (id=" + id + ").");
            }

            log.warn("Insufficient stock on decrement [id={}, sku='{}', requested={}, available={}, "
                            + "reason='{}', actor='{}']",
                    id, existing.getSkuCode(), quantity, existing.getAvailableQuantity(),
                    reason, currentActor());
            throw new InsufficientStockException(
                    id, existing.getSkuCode(), quantity, existing.getAvailableQuantity());
        }

        // Persistence context was cleared by @Modifying -> re-queries fresh DB state + category
        Product updated = findProductOrThrow(id);
        evictProductCaches(updated.getId(), updated.getSkuCode(), null);

        log.info("Stock decremented [id={}, sku='{}', delta=-{}, newAvailable={}, reason='{}', actor='{}']",
                updated.getId(),
                updated.getSkuCode(),
                quantity,
                updated.getAvailableQuantity(),
                reason,
                currentActor());

        return ProductResponse.from(updated);
    }

    /**
     * Atomically restores or adds stock (warehouse restock or order cancellation).
     * Allowed for {@code ROLE_MANAGER} and {@code ROLE_ADMIN}. Intentionally permits
     * restocking soft-deleted products so cancelled orders reconcile cleanly.
     */
    @Override
    @Transactional
    public ProductResponse incrementStock(UUID id, StockUpdateRequest request) {
        int quantity = request.quantity();
        String reason = formatReason(request.reason());

        // Atomic UPDATE with clearAutomatically=true + flushAutomatically=true
        int updatedRows = productRepository.incrementStock(id, quantity, Instant.now());
        if (updatedRows == 0) {
            throw new ResourceNotFoundException("Product not found with id: " + id);
        }

        // Re-queries committed post-increment row + parent category
        Product updated = findProductOrThrow(id);
        evictProductCaches(updated.getId(), updated.getSkuCode(), null);

        log.info("Stock incremented [id={}, sku='{}', delta=+{},"
                        + " newAvailable={}, active={}, reason='{}', actor='{}']",
                updated.getId(),
                updated.getSkuCode(),
                quantity,
                updated.getAvailableQuantity(),
                updated.isActive(),
                reason,
                currentActor());

        return ProductResponse.from(updated);
    }

    // ── Search & Pagination Helpers ───────────────────────────────────────────

    private PageResponse<ProductResponse> executeSearch(ProductSearchCriteria criteria,
                                                        Boolean activeFilter,
                                                        Pageable pageable,
                                                        String scope) {
        String keyword = criteria != null ? criteria.keyword() : null;
        UUID categoryId = criteria != null ? criteria.categoryId() : null;
        String categorySlug = criteria != null ? criteria.categorySlug() : null;
        BigDecimal minPrice = criteria != null ? criteria.minPrice() : null;
        BigDecimal maxPrice = criteria != null ? criteria.maxPrice() : null;
        Boolean inStockOnly = criteria != null ? criteria.inStockOnly() : null;

        // Cross-field validation kept here (not @AssertTrue on DTO) to keep OpenAPI clean
        if (minPrice != null && maxPrice != null && minPrice.compareTo(maxPrice) > 0) {
            throw new IllegalArgumentException(
                    "Minimum price (" + minPrice + ") cannot exceed maximum price (" + maxPrice + ").");
        }

        Pageable safePageable = normalizePageable(pageable);

        Specification<Product> spec = ProductSpecification.withFilters(
                keyword,
                categoryId,
                categorySlug,
                minPrice,
                maxPrice,
                inStockOnly,
                activeFilter
        );

        Page<ProductResponse> page = productRepository.findAll(spec, safePageable)
                .map(ProductResponse::from);

        log.debug("Product search [scope={}, page={}, size={}, sort='{}', active={}, "
                        + "returned={}, totalElements={}]",
                scope,
                safePageable.getPageNumber(),
                safePageable.getPageSize(),
                safePageable.getSort(),
                activeFilter,
                page.getNumberOfElements(),
                page.getTotalElements());

        return PageResponse.from(page);
    }

    // Clamps page size and validates sort fields against the explicit entity allowlist
    private Pageable normalizePageable(Pageable pageable) {
        if (pageable == null || pageable.isUnpaged()) {
            return PageRequest.of(0, DEFAULT_PAGE_SIZE, DEFAULT_SORT);
        }
        int page = Math.max(0, pageable.getPageNumber());
        int size = Math.min(Math.max(1, pageable.getPageSize()), MAX_PAGE_SIZE);
        Sort sort = buildValidatedSort(pageable.getSort());
        return PageRequest.of(page, size, sort);
    }

    private Sort buildValidatedSort(Sort requestedSort) {
        if (requestedSort == null || requestedSort.isUnsorted()) {
            return DEFAULT_SORT;
        }
        List<Sort.Order> orders = new ArrayList<>();
        boolean hasIdOrder = false;

        for (Sort.Order order : requestedSort) {
            String property = order.getProperty();
            if (!ALLOWED_SORT_FIELDS.contains(property)) {
                throw new IllegalArgumentException(
                        "Invalid sort field '" + property + "'. Allowed fields: " + ALLOWED_SORT_FIELDS_TEXT);
            }
            if ("id".equals(property)) {
                hasIdOrder = true;
            }
            orders.add(order);
        }

        // Unique tiebreaker prevents items from repeating or disappearing across pages
        if (!hasIdOrder) {
            orders.add(Sort.Order.asc("id"));
        }
        return Sort.by(orders);
    }

    // ── Internal Lookup & Validation Helpers ──────────────────────────────────

    private Product findProductOrThrow(UUID id) {
        return productRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Product not found with id: " + id));
    }

    private Category findActiveCategoryOrThrow(UUID categoryId) {
        Category category = categoryRepository.findById(categoryId)
                .orElseThrow(() -> new ResourceNotFoundException(
                        "Category not found with id: " + categoryId));
        if (!category.isActive()) {
            throw new IllegalStateException(
                    "Cannot assign product to inactive category '" + category.getCategoryName()
                            + "' (id=" + categoryId + ").");
        }
        return category;
    }

    // Avoids an extra category SELECT when unchanged; blocks moving an active product into a hidden category
    private Category resolveTargetCategory(Product existing, UUID targetCategoryId) {
        Category current = existing.getCategory();
        if (current.getId().equals(targetCategoryId)) {
            return current;
        }
        Category target = categoryRepository.findById(targetCategoryId)
                .orElseThrow(() -> new ResourceNotFoundException(
                        "Category not found with id: " + targetCategoryId));
        if (existing.isActive() && !target.isActive()) {
            throw new IllegalStateException(
                    "Cannot move active product '" + existing.getSkuCode()
                            + "' to inactive category '" + target.getCategoryName() + "'.");
        }
        return target;
    }

    private String normalizeRequiredSku(String skuCode) {
        if (!StringUtils.hasText(skuCode)) {
            throw new IllegalArgumentException("SKU code must not be blank.");
        }
        return skuCode.strip().toUpperCase(Locale.ROOT);
    }

    private String formatReason(String reason) {
        return StringUtils.hasText(reason) ? reason : "UNSPECIFIED";
    }

    // ── Redis Cache Invalidation Helpers ──────────────────────────────────────

    /**
     * Evicts {@code product-by-id} and {@code product-by-sku} (including a renamed SKU when
     * {@code secondarySku} differs). Deferred until PostgreSQL commit by {@code RedisConfig}'s
     * {@code transactionAware()} cache manager.
     */
    private void evictProductCaches(UUID id, String primarySku, String secondarySku) {
        evictCacheKey(RedisConfig.CACHE_PRODUCT_BY_ID, id);
        if (StringUtils.hasText(primarySku)) {
            evictCacheKey(RedisConfig.CACHE_PRODUCT_BY_SKU, primarySku);
        }
        if (StringUtils.hasText(secondarySku) && !secondarySku.equals(primarySku)) {
            evictCacheKey(RedisConfig.CACHE_PRODUCT_BY_SKU, secondarySku);
        }
    }

    private void evictCacheKey(String cacheName, Object key) {
        try {
            Cache cache = cacheManager.getCache(cacheName);
            if (cache != null) {
                cache.evict(key);
                log.debug("Scheduled Redis cache eviction [cache={}, key={}]", cacheName, key);
            }
        } catch (RuntimeException ex) {
            log.error("Redis cache eviction failed [cache={}, key={}]; entry may stay stale until TTL: {}",
                    cacheName, key, ex.getMessage());
        }
    }

    // ── Audit Helper ──────────────────────────────────────────────────────────

    // Reads the authenticated username set by JwtAuthenticationFilter (never touches user_db)
    private String currentActor() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.isAuthenticated()
                && StringUtils.hasText(authentication.getName())) {
            return authentication.getName();
        }
        return "system";
    }
}
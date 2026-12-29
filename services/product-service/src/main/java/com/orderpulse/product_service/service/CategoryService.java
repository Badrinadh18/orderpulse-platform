package com.orderpulse.product_service.service;

import com.orderpulse.product_service.dto.request.CategoryRequest;
import com.orderpulse.product_service.dto.response.CategoryResponse;

import java.util.List;
import java.util.UUID;

/**
 * Service contract coordinating catalog category reads, mutations, lifecycle guards,
 * and Redis cache boundaries for {@code product-service}.
 *
 * <p>Separates public storefront operations (strictly {@code active = true}) from admin
 * operations (active and soft-hidden records) so {@code SecurityConfig}'s URL rules map
 * cleanly to service methods without mixing visibility flags or polluting Redis caches.
 *
 * <p>Transaction boundaries ({@code @Transactional}) and caching annotations
 * ({@code @Cacheable}, {@code @CacheEvict}) live strictly on {@code CategoryServiceImpl}.
 */
public interface CategoryService {

    // ── Storefront Reads (public GET, active = true only) ─────────────────────

    /**
     * Returns all active categories sorted alphabetically for storefront navigation.
     *
     * <p>Cached in {@code RedisConfig.CACHE_CATEGORIES} (30-minute TTL).
     */
    List<CategoryResponse> getActiveCategories();

    /**
     * Looks up a single active category by its normalized lowercase URL slug.
     *
     * <p>Cached in {@code RedisConfig.CACHE_CATEGORY_BY_SLUG} (30-minute TTL).
     *
     * @throws com.orderpulse.common.exception.ResourceNotFoundException if missing or inactive
     */
    CategoryResponse getActiveCategoryBySlug(String urlSlug);

    /**
     * Looks up a single active category by UUID for storefront filtering or detail views.
     *
     * @throws com.orderpulse.common.exception.ResourceNotFoundException if missing or inactive
     */
    CategoryResponse getActiveCategoryById(UUID id);

    // ── Admin / Management Reads (includes soft-hidden categories) ────────────

    /**
     * Returns every category (active and soft-hidden) sorted alphabetically for the admin console.
     */
    List<CategoryResponse> getAllCategories();

    /**
     * Looks up any category by UUID regardless of its {@code active} state.
     *
     * @throws com.orderpulse.common.exception.ResourceNotFoundException if no category exists with {@code id}
     */
    CategoryResponse getCategoryById(UUID id);

    // ── Write & Lifecycle Operations (manager/admin) ──────────────────────────

    /**
     * Creates a new active category. Auto-generates {@code urlSlug} from {@code categoryName}
     * when omitted or blank, and enforces case-insensitive name and slug uniqueness.
     *
     * @throws com.orderpulse.common.exception.DuplicateResourceException if name or slug already exists
     * @throws IllegalArgumentException if {@code categoryName} cannot produce a valid URL slug
     */
    CategoryResponse createCategory(CategoryRequest request);

    /**
     * Updates an existing category's name, slug, and description while excluding {@code id}
     * from uniqueness checks. Evicts category caches—and clears product caches when
     * {@code categoryName} or {@code urlSlug} changes so flattened {@code ProductResponse}
     * metadata never goes stale.
     *
     * @throws com.orderpulse.common.exception.ResourceNotFoundException if no category exists with {@code id}
     * @throws com.orderpulse.common.exception.DuplicateResourceException if name or slug collides with another row
     * @throws IllegalArgumentException if {@code categoryName} cannot produce a valid URL slug
     */
    CategoryResponse updateCategory(UUID id, CategoryRequest request);

    /**
     * Soft-hides a category ({@code active = false}) after verifying no active products
     * remain assigned to it. Idempotent if the category is already inactive.
     *
     * @throws com.orderpulse.common.exception.ResourceNotFoundException if no category exists with {@code id}
     * @throws IllegalStateException if active products still reference this category ({@code 409 Conflict})
     */
    CategoryResponse deactivateCategory(UUID id);

    /**
     * Restores a soft-hidden category ({@code active = true}). Idempotent if already active.
     *
     * @throws com.orderpulse.common.exception.ResourceNotFoundException if no category exists with {@code id}
     */
    CategoryResponse reactivateCategory(UUID id);
}
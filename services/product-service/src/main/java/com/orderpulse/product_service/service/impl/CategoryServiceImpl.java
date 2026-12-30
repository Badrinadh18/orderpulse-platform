package com.orderpulse.product_service.service.impl;

import com.orderpulse.common.exception.DuplicateResourceException;
import com.orderpulse.common.exception.ResourceNotFoundException;
import com.orderpulse.product_service.config.RedisConfig;
import com.orderpulse.product_service.dto.request.CategoryRequest;
import com.orderpulse.product_service.dto.response.CategoryResponse;
import com.orderpulse.product_service.entity.Category;
import com.orderpulse.product_service.repository.CategoryRepository;
import com.orderpulse.product_service.repository.ProductRepository;
import com.orderpulse.product_service.service.CategoryService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.text.Normalizer;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Default implementation of {@link CategoryService} coordinating PostgreSQL persistence,
 * active-product lifecycle guards, URL slug normalization, and Redis cache invalidation.
 *
 * <p>Class-level {@code @Transactional(readOnly = true)} optimizes read queries and disables
 * Hibernate dirty-checking snapshots; write methods explicitly opt into read-write transactions.
 * Cache evictions go through {@link RedisConfig}'s {@code transactionAware()} {@link CacheManager}
 * so Redis mutations only execute after PostgreSQL commits.
 */
@Slf4j
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class CategoryServiceImpl implements CategoryService {

    // Single key used inside CACHE_CATEGORIES so invalidation avoids a Redis SCAN/clear
    private static final String CATEGORIES_LIST_KEY = "all";
    private static final int MIN_SLUG_LENGTH = 2;

    // Precompiled regexes used when auto-generating URL-safe slugs from category names
    private static final Pattern COMBINING_MARKS = Pattern.compile("\\p{InCombiningDiacriticalMarks}+");
    private static final Pattern APOSTROPHES = Pattern.compile("['’]");
    private static final Pattern NON_ALPHANUMERIC = Pattern.compile("[^a-z0-9]+");
    private static final Pattern EDGE_HYPHENS = Pattern.compile("(^-+|-+$)");

    private final CategoryRepository categoryRepository;
    private final ProductRepository productRepository;
    private final CacheManager cacheManager;

    // ── Storefront Reads (public GET, active = true only) ─────────────────────

    /**
     * Loads all active categories alphabetically for storefront navigation.
     * Cached in {@code categories::all} (30-minute TTL); DB log fires only on cache miss.
     */
    @Override
    @Cacheable(cacheNames = RedisConfig.CACHE_CATEGORIES, key = "'" + CATEGORIES_LIST_KEY + "'")
    public List<CategoryResponse> getActiveCategories() {
        List<CategoryResponse> categories = categoryRepository
                .findAllByActiveTrueOrderByCategoryNameAsc()
                .stream()
                .map(CategoryResponse::from)
                .toList();

        log.debug("Cache miss: loaded {} active categories from database", categories.size());
        return categories;
    }

    /**
     * Looks up a single active category by URL slug.
     * Normalizes the cache key in SpEL so mixed-case or padded inputs share one Redis entry.
     */
    @Override
    @Cacheable(
            cacheNames = RedisConfig.CACHE_CATEGORY_BY_SLUG,
            key = "#urlSlug == null ? '' : #urlSlug.strip().toLowerCase(T(java.util.Locale).ROOT)"
    )
    public CategoryResponse getActiveCategoryBySlug(String urlSlug) {
        String normalizedSlug = normalizeRequiredSlug(urlSlug);
        log.debug("Cache miss: fetching active category by slug='{}'", normalizedSlug);

        Category category = categoryRepository.findByUrlSlugAndActiveTrue(normalizedSlug)
                .orElseThrow(() -> new ResourceNotFoundException(
                        "Active category not found with slug: " + normalizedSlug));

        return CategoryResponse.from(category);
    }

    /**
     * Looks up a single active category by UUID for storefront detail/filter endpoints.
     * Uncached because storefront navigation reads primarily by list or slug.
     */
    @Override
    public CategoryResponse getActiveCategoryById(UUID id) {
        log.debug("Fetching active category by id={}", id);

        Category category = categoryRepository.findById(id)
                .filter(Category::isActive)
                .orElseThrow(() -> new ResourceNotFoundException(
                        "Active category not found with id: " + id));

        return CategoryResponse.from(category);
    }

    // ── Admin / Management Reads (includes soft-hidden categories) ────────────

    /**
     * Returns all categories (active and soft-hidden) alphabetically for the admin console.
     * Intentionally uncached so hidden categories never leak into public storefront caches.
     */
    @Override
    public List<CategoryResponse> getAllCategories() {
        List<CategoryResponse> categories = categoryRepository
                .findAllByOrderByCategoryNameAsc()
                .stream()
                .map(CategoryResponse::from)
                .toList();

        log.debug("Admin listing loaded {} total categories (active + inactive)", categories.size());
        return categories;
    }

    /**
     * Looks up any category by UUID regardless of {@code active} status (admin/manager view).
     */
    @Override
    public CategoryResponse getCategoryById(UUID id) {
        log.debug("Admin lookup for category id={}", id);
        return CategoryResponse.from(findCategoryOrThrow(id));
    }

    // ── Write & Lifecycle Operations (ROLE_MANAGER + ROLE_ADMIN) ──────────────

    /**
     * Creates a new active category, auto-generating a URL slug if omitted.
     * Uniqueness is checked pre-insert for clean 409 responses; PostgreSQL unique indexes
     * remain the final concurrency safety net via {@code GlobalExceptionHandler}.
     */
    @Override
    @Transactional
    public CategoryResponse createCategory(CategoryRequest request) {
        boolean slugAutoGenerated = !StringUtils.hasText(request.urlSlug());
        String resolvedSlug = resolveSlug(request);

        ensureUniqueNameForCreate(request.categoryName());
        ensureUniqueSlugForCreate(resolvedSlug);

        // Explicitly set active(true) so creation works regardless of @Builder.Default
        Category category = Category.builder()
                .categoryName(request.categoryName())
                .urlSlug(resolvedSlug)
                .description(request.description())
                .active(true)
                .build();

        // Flush immediately so DB-generated UUID and timestamps are populated on the DTO
        Category saved = categoryRepository.saveAndFlush(category);

        // Invalidate menu list cache (new slug cannot already exist because cache-null-values=false)
        evictCategoryCaches(null, null);

        log.info("Category created [id={}, name='{}', slug='{}', slugSource={}, actor='{}']",
                saved.getId(),
                saved.getCategoryName(),
                saved.getUrlSlug(),
                slugAutoGenerated ? "auto-generated" : "provided",
                currentActor());

        return CategoryResponse.from(saved);
    }

    /**
     * Updates an existing category's name, slug, and description while excluding its own ID
     * from uniqueness checks. Evicts both old and new slug entries, and clears product caches
     * only when {@code categoryName} or {@code urlSlug} changed (description edits keep them warm).
     */
    @Override
    @Transactional
    public CategoryResponse updateCategory(UUID id, CategoryRequest request) {
        Category existing = findCategoryOrThrow(id);

        String oldName = existing.getCategoryName();
        String oldSlug = existing.getUrlSlug();
        String newSlug = resolveSlug(request);

        ensureUniqueNameForUpdate(request.categoryName(), id);
        ensureUniqueSlugForUpdate(newSlug, id);

        // Exact equals detects case-only renames (e.g., "electronics" -> "Electronics")
        // so flattened ProductResponse.categoryName stays accurate in Redis
        boolean nameChanged = !oldName.equals(request.categoryName());
        boolean slugChanged = !oldSlug.equals(newSlug);

        existing.setCategoryName(request.categoryName());
        existing.setUrlSlug(newSlug);
        existing.setDescription(request.description());

        // Flush so Hibernate @UpdateTimestamp populates the fresh updatedAt in the returned DTO
        Category updated = categoryRepository.saveAndFlush(existing);

        // Evict category menu + old slug (and new slug if renamed to ensure no stale entry)
        evictCategoryCaches(oldSlug, slugChanged ? newSlug : null);

        boolean productCachesCleared = false;
        if (nameChanged || slugChanged) {
            clearProductCaches();
            productCachesCleared = true;
        }

        log.info("Category updated [id={}, oldName='{}', newName='{}', oldSlug='{}', newSlug='{}', "
                        + "productCachesCleared={}, actor='{}']",
                updated.getId(),
                oldName,
                updated.getCategoryName(),
                oldSlug,
                updated.getUrlSlug(),
                productCachesCleared,
                currentActor());

        return CategoryResponse.from(updated);
    }

    // ── Admin-Only Lifecycle Operations (ROLE_ADMIN enforced in controller) ───

    /**
     * Soft-hides a category after verifying no active products remain assigned to it.
     * Idempotent when called on an already inactive category.
     */
    @Override
    @Transactional
    public CategoryResponse deactivateCategory(UUID id) {
        Category category = findCategoryOrThrow(id);

        if (!category.isActive()) {
            log.debug("Category deactivate no-op: already inactive [id={}, slug='{}', actor='{}']",
                    id, category.getUrlSlug(), currentActor());
            return CategoryResponse.from(category);
        }

        // Guard prevents storefront products from belonging to a hidden parent category
        if (productRepository.existsByCategoryIdAndActiveTrue(id)) {
            log.warn("Blocked category deactivation: active products exist [id={}, name='{}', actor='{}']",
                    id, category.getCategoryName(), currentActor());
            throw new IllegalStateException(
                    "Cannot deactivate category '" + category.getCategoryName()
                            + "' because active products are still assigned to it.");
        }

        category.setActive(false);
        Category updated = categoryRepository.saveAndFlush(category);

        evictCategoryCaches(updated.getUrlSlug(), null);

        log.info("Category deactivated [id={}, name='{}', slug='{}', actor='{}']",
                updated.getId(), updated.getCategoryName(), updated.getUrlSlug(), currentActor());

        return CategoryResponse.from(updated);
    }

    /**
     * Restores a soft-hidden category so it reappears in storefront navigation.
     * Idempotent when called on an already active category.
     */
    @Override
    @Transactional
    public CategoryResponse reactivateCategory(UUID id) {
        Category category = findCategoryOrThrow(id);

        if (category.isActive()) {
            log.debug("Category reactivate no-op: already active [id={}, slug='{}', actor='{}']",
                    id, category.getUrlSlug(), currentActor());
            return CategoryResponse.from(category);
        }

        category.setActive(true);
        Category updated = categoryRepository.saveAndFlush(category);

        evictCategoryCaches(updated.getUrlSlug(), null);

        log.info("Category reactivated [id={}, name='{}', slug='{}', actor='{}']",
                updated.getId(), updated.getCategoryName(), updated.getUrlSlug(), currentActor());

        return CategoryResponse.from(updated);
    }

    // ── Internal Lookup & Uniqueness Guards ───────────────────────────────────

    private Category findCategoryOrThrow(UUID id) {
        return categoryRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Category not found with id: " + id));
    }

    private void ensureUniqueNameForCreate(String categoryName) {
        if (categoryRepository.existsByCategoryNameIgnoreCase(categoryName)) {
            throw new DuplicateResourceException("Category name already exists: " + categoryName);
        }
    }

    private void ensureUniqueSlugForCreate(String urlSlug) {
        if (categoryRepository.existsByUrlSlug(urlSlug)) {
            throw new DuplicateResourceException("Category slug already exists: " + urlSlug);
        }
    }

    private void ensureUniqueNameForUpdate(String categoryName, UUID currentId) {
        if (categoryRepository.existsByCategoryNameIgnoreCaseAndIdNot(categoryName, currentId)) {
            throw new DuplicateResourceException("Category name already exists: " + categoryName);
        }
    }

    private void ensureUniqueSlugForUpdate(String urlSlug, UUID currentId) {
        if (categoryRepository.existsByUrlSlugAndIdNot(urlSlug, currentId)) {
            throw new DuplicateResourceException("Category slug already exists: " + urlSlug);
        }
    }

    // ── Slug Normalization & Generation ───────────────────────────────────────

    private String normalizeRequiredSlug(String urlSlug) {
        if (!StringUtils.hasText(urlSlug)) {
            throw new IllegalArgumentException("Category slug must not be blank.");
        }
        return urlSlug.strip().toLowerCase(Locale.ROOT);
    }

    private String resolveSlug(CategoryRequest request) {
        if (StringUtils.hasText(request.urlSlug())) {
            return request.urlSlug().strip().toLowerCase(Locale.ROOT);
        }
        return generateSlug(request.categoryName());
    }

    /**
     * Converts a display name into a URL-safe lowercase hyphenated slug
     * (e.g., {@code "Men's & Café Wear"} -&gt; {@code "mens-cafe-wear"}).
     */
    private String generateSlug(String categoryName) {
        if (!StringUtils.hasText(categoryName)) {
            throw new IllegalArgumentException(
                    "Category name is required to auto-generate a URL slug.");
        }

        // Strip Unicode accents so Latin diacritics fold cleanly into ASCII letters
        String asciiFolded = Normalizer.normalize(categoryName.strip(), Normalizer.Form.NFD);
        asciiFolded = COMBINING_MARKS.matcher(asciiFolded).replaceAll("");

        String lowercase = asciiFolded.toLowerCase(Locale.ROOT);
        String withoutApostrophes = APOSTROPHES.matcher(lowercase).replaceAll("");
        String hyphenated = NON_ALPHANUMERIC.matcher(withoutApostrophes).replaceAll("-");
        String slug = EDGE_HYPHENS.matcher(hyphenated).replaceAll("");

        if (slug.length() < MIN_SLUG_LENGTH) {
            throw new IllegalArgumentException(
                    "Cannot generate a valid URL slug (minimum 2 alphanumeric characters) from '"
                            + categoryName + "'. Please provide an explicit urlSlug.");
        }
        return slug;
    }

    // ── Redis Cache Invalidation Helpers ──────────────────────────────────────

    /**
     * Invalidates the single storefront menu key plus optional old/new slug keys.
     * Relies on {@code RedisConfig}'s {@code transactionAware()} cache manager so
     * Redis evictions only fire after the PostgreSQL transaction commits.
     */
    private void evictCategoryCaches(String primarySlug, String secondarySlug) {
        evictCacheKey(RedisConfig.CACHE_CATEGORIES, CATEGORIES_LIST_KEY);

        if (StringUtils.hasText(primarySlug)) {
            evictCacheKey(RedisConfig.CACHE_CATEGORY_BY_SLUG, primarySlug);
        }
        if (StringUtils.hasText(secondarySlug) && !secondarySlug.equals(primarySlug)) {
            evictCacheKey(RedisConfig.CACHE_CATEGORY_BY_SLUG, secondarySlug);
        }
    }

    /**
     * Clears both product caches when a category's name or slug changes because
     * {@code ProductResponse} stores flattened {@code categoryName} and {@code categorySlug}.
     */
    private void clearProductCaches() {
        clearCache(RedisConfig.CACHE_PRODUCT_BY_ID);
        clearCache(RedisConfig.CACHE_PRODUCT_BY_SKU);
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

    private void clearCache(String cacheName) {
        try {
            Cache cache = cacheManager.getCache(cacheName);
            if (cache != null) {
                cache.clear();
                log.debug("Scheduled Redis cache clear [cache={}]", cacheName);
            }
        } catch (RuntimeException ex) {
            log.error("Redis cache clear failed [cache={}]; entries may stay stale until TTL: {}",
                    cacheName, ex.getMessage());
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
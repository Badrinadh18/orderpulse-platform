package com.orderpulse.product_service.repository;

import com.orderpulse.product_service.entity.Category;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Spring Data JPA repository for {@link Category} entities in {@code product_db}.
 *
 * <p>Relies on derived query methods backed by the indexes in {@code V1__init_products.sql}
 * ({@code idx_categories_name}, {@code idx_categories_slug}). Every query intentionally maps
 * to a real storefront or admin operation in {@code CategoryService}.
 */
public interface CategoryRepository extends JpaRepository<Category, UUID> {

    // Public storefront lookup by URL slug (ignores soft-hidden categories)
    Optional<Category> findByUrlSlugAndActiveTrue(String urlSlug);

    // Admin/internal lookup by URL slug (includes soft-hidden categories, e.g., to reactivate)
    Optional<Category> findByUrlSlug(String urlSlug);

    // Public storefront category menu, sorted alphabetically
    List<Category> findAllByActiveTrueOrderByCategoryNameAsc();

    // Admin/manager listing showing both active and soft-hidden categories
    List<Category> findAllByOrderByCategoryNameAsc();

    // Create-time duplicate checks (return clean 409 Conflict before hitting DB unique indexes)
    boolean existsByCategoryNameIgnoreCase(String categoryName);

    boolean existsByUrlSlug(String urlSlug);

    // Update-time duplicate checks (exclude the current category ID so unchanged fields pass)
    boolean existsByCategoryNameIgnoreCaseAndIdNot(String categoryName, UUID id);

    boolean existsByUrlSlugAndIdNot(String urlSlug, UUID id);
}
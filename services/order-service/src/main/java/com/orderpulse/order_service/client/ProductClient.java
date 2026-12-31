package com.orderpulse.order_service.client;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * Declarative OpenFeign client for synchronous calls from {@code order-service} to
 * {@code product-service} (resolved via Eureka service ID {@code product-service}).
 *
 * <p><b>Global Config Note:</b> Intentionally omits {@code configuration = FeignConfig.class}
 * because {@code FeignConfig} is already a {@code @Configuration} inside the component-scan
 * tree and applies globally to all Feign clients (avoids duplicate child-context beans).</p>
 *
 * <p><b>HTTP PATCH Requirement:</b> {@code decrementStock} and {@code incrementStock} use
 * {@code @PatchMapping}, which requires {@code io.github.openfeign:feign-hc5} on the
 * classpath (JDK {@code HttpURLConnection} rejects {@code PATCH}).</p>
 *
 * <p><b>RBAC &amp; ThreadLocal Note:</b> Both stock endpoints accept an explicit
 * {@code Authorization} header for two reasons:</p>
 * <ol>
 *   <li>{@code ProductController.decrementStock} requires {@code ROLE_ADMIN} and
 *       {@code incrementStock} requires {@code ROLE_MANAGER} or {@code ROLE_ADMIN} —
 *       forwarding a customer's {@code ROLE_USER} JWT returns {@code 403 Forbidden}.
 *       Pass a short-lived internal service token carrying {@code ROLE_ADMIN}.</li>
 *   <li>Resilience4j {@code TimeLimiter} executes Feign calls on a worker thread where
 *       {@code RequestContextHolder} ({@code ThreadLocal}) is empty. Passing the header
 *       explicitly bypasses {@code FeignConfig.bearerTokenForwardingInterceptor()}.</li>
 * </ol>
 */
@FeignClient(
        name = "product-service",
        path = "/api/v1/products",
        fallbackFactory = ProductClientFallbackFactory.class
)
public interface ProductClient {

    /**
     * Fetches a single active product by UUID ({@code GET /api/v1/products/{id}}).
     * Public storefront endpoint — returns {@code 404} if missing, soft-deleted, or
     * assigned to an inactive category.
     */
    @GetMapping("/{id}")
    ProductSummary getProductById(@PathVariable("id") UUID productId);

    /**
     * Fetches a single active product by SKU ({@code GET /api/v1/products/sku/{skuCode}}).
     * Public storefront endpoint — {@code product-service} normalizes SKU to uppercase.
     */
    @GetMapping("/sku/{skuCode}")
    ProductSummary getProductBySku(@PathVariable("skuCode") String skuCode);

    /**
     * Atomically deducts stock for an active product
     * ({@code PATCH /api/v1/products/{id}/stock/decrement}).
     *
     * <p>Requires {@code ROLE_ADMIN} in {@code authorization}. Errors map via
     * {@code FeignConfig.ProblemDetailErrorDecoder} to {@code 404} (missing),
     * {@code 409 RESOURCE_CONFLICT} (inactive), or {@code 409 INSUFFICIENT_STOCK}.</p>
     *
     * @param productId     target product UUID
     * @param request       positive unit delta (1–100,000) and optional audit reason
     * @param authorization {@code "Bearer <internal-admin-jwt>"} header
     * @return refreshed post-decrement product snapshot
     */
    @PatchMapping("/{id}/stock/decrement")
    ProductSummary decrementStock(@PathVariable("id") UUID productId,
                                  @RequestBody StockUpdateRequest request,
                                  @RequestHeader(HttpHeaders.AUTHORIZATION) String authorization);

    /**
     * Atomically restores stock ({@code PATCH /api/v1/products/{id}/stock/increment}),
     * e.g., compensating rollback on order failure or cancellation.
     *
     * <p>Requires {@code ROLE_MANAGER} or {@code ROLE_ADMIN} in {@code authorization}.
     * Permits restocking soft-deleted products so discontinued items still reconcile.</p>
     *
     * @param productId     target product UUID
     * @param request       positive unit delta (1–100,000) and optional audit reason
     * @param authorization {@code "Bearer <internal-admin-jwt>"} header
     * @return refreshed post-increment product snapshot
     */
    @PatchMapping("/{id}/stock/increment")
    ProductSummary incrementStock(@PathVariable("id") UUID productId,
                                  @RequestBody StockUpdateRequest request,
                                  @RequestHeader(HttpHeaders.AUTHORIZATION) String authorization);

    /**
     * Local mirror of {@code product-service}'s {@code StockUpdateRequest} so the two
     * microservices stay decoupled at the Maven level.
     */
    record StockUpdateRequest(Integer quantity, String reason) {

        private static final int MIN_QUANTITY = 1;
        private static final int MAX_QUANTITY = 100_000;
        private static final int MAX_REASON_LENGTH = 200;

        public StockUpdateRequest {
            if (quantity == null || quantity < MIN_QUANTITY || quantity > MAX_QUANTITY) {
                throw new IllegalArgumentException(
                        "Stock quantity must be between " + MIN_QUANTITY + " and " + MAX_QUANTITY + ": " + quantity);
            }
            if (reason == null) {
                reason = null;
            } else {
                String stripped = reason.strip();
                if (stripped.length() > MAX_REASON_LENGTH) {
                    throw new IllegalArgumentException(
                            "Stock update reason must not exceed " + MAX_REASON_LENGTH + " characters");
                }
                reason = stripped.isEmpty() ? null : stripped;
            }
        }
    }

    /**
     * Decoupled projection matching {@code product-service}'s {@code ProductResponse}
     * field names verbatim. Extra fields ({@code description}, {@code createdAt},
     * {@code updatedAt}) and future additive properties are safely ignored.
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    record ProductSummary(
            UUID id,
            String skuCode,
            String productName,
            BigDecimal unitPrice,
            int availableQuantity,
            boolean inStock,
            UUID categoryId,
            String categoryName,
            String categorySlug,
            String primaryImageUrl,
            boolean active
    ) {
    }
}
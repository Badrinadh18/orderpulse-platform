package com.orderpulse.order_service.exception;

import com.orderpulse.common.exception.BaseDomainException;
import lombok.Getter;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ResponseStatus;

import java.io.Serial;
import java.util.Objects;
import java.util.UUID;

/**
 * Thrown when {@code product-service} rejects a stock reservation because the
 * requested quantity exceeds the product's current sellable stock.
 *
 * <p><b>Cross-Service Mirror:</b> Carries the exact same four structured fields
 * and message format as {@code product-service}'s {@code InsufficientStockException}
 * so {@code FeignConfig}'s {@code ErrorDecoder} can translate a downstream
 * {@code 409 Conflict} {@code ProblemDetail} cleanly without coupling the two modules.</p>
 *
 * <p>Lives strictly inside {@code order-service} and extends {@link BaseDomainException}
 * (a {@link RuntimeException}) so active {@code @Transactional} boundaries roll back
 * automatically. Intercepted by {@code GlobalExceptionHandler} to return an RFC 9457
 * {@code ProblemDetail} response with HTTP {@code 409 Conflict}.</p>
 */
@Getter
@ResponseStatus(HttpStatus.CONFLICT)
public class InsufficientStockException extends BaseDomainException {

    /**
     * Machine-readable error code aligned with {@link BaseDomainException}.
     * Uses {@code INSUFFICIENT_STOCK} (rather than {@code OUT_OF_STOCK}) because
     * rejections also happen when partial stock exists (e.g., requested 5, available 2).
     */
    public static final String ERROR_CODE = "INSUFFICIENT_STOCK";

    // Compile-time verified serialization UID (Java 14+); matches existing exception conventions
    @Serial
    private static final long serialVersionUID = 1L;

    // Structured fields read by GlobalExceptionHandler as RFC 9457 ProblemDetail properties
    private final UUID productId;
    private final String skuCode;
    private final int requestedQuantity;
    private final int availableQuantity;

    /**
     * Single canonical constructor — every field is guaranteed populated (zero null ambiguity).
     *
     * <p>Example message:
     * {@code "Insufficient stock for product 'SKU-101' (id=...): requested 5, available 2"}</p>
     *
     * @param productId         UUID of the product that lacked sufficient stock
     * @param skuCode           product SKU code (trimmed before storing)
     * @param requestedQuantity units requested by the order (must be {@code > 0})
     * @param availableQuantity sellable units reported available (must be {@code >= 0})
     */
    public InsufficientStockException(UUID productId,
                                      String skuCode,
                                      int requestedQuantity,
                                      int availableQuantity) {
        super(ERROR_CODE, buildMessage(productId, skuCode, requestedQuantity, availableQuantity));
        this.productId = productId;
        this.skuCode = skuCode.trim();
        this.requestedQuantity = requestedQuantity;
        this.availableQuantity = availableQuantity;
    }

    /**
     * Validates arguments before invoking {@code super(...)} and formats the message
     * identically to {@code product-service}'s {@code InsufficientStockException}.
     *
     * <p>Intentionally validates only {@code requestedQuantity > 0} and
     * {@code availableQuantity >= 0} (without asserting {@code available < requested})
     * so an unusual downstream snapshot never converts a {@code 409} into a {@code 500}.</p>
     */
    private static String buildMessage(UUID productId,
                                       String skuCode,
                                       int requestedQuantity,
                                       int availableQuantity) {
        Objects.requireNonNull(productId, "productId must not be null");
        if (skuCode == null || skuCode.isBlank()) {
            throw new IllegalArgumentException("skuCode must not be blank");
        }
        if (requestedQuantity <= 0) {
            throw new IllegalArgumentException(
                    "requestedQuantity must be greater than 0: " + requestedQuantity);
        }
        if (availableQuantity < 0) {
            throw new IllegalArgumentException(
                    "availableQuantity must not be negative: " + availableQuantity);
        }
        return String.format(
                "Insufficient stock for product '%s' (id=%s): requested %d, available %d",
                skuCode.trim(), productId, requestedQuantity, availableQuantity
        );
    }
}
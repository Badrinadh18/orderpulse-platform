package com.orderpulse.product_service.exception;

import lombok.Getter;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ResponseStatus;

import java.io.Serial;
import java.util.UUID;

/**
 * Thrown when a stock deduction request exceeds a product's current sellable quantity.
 *
 * <p>Lives strictly inside {@code product-service} (not {@code common-lib}) because
 * inventory semantics are domain-specific to the catalog/stock service. Extends
 * {@link RuntimeException} so active {@code @Transactional} boundaries roll back
 * automatically. Intercepted by {@code GlobalExceptionHandler} to return an
 * RFC 9457 {@code ProblemDetail} response with HTTP {@code 409 Conflict}.
 */
@Getter
@ResponseStatus(HttpStatus.CONFLICT)
public class InsufficientStockException extends RuntimeException {

    // Compile-time verified serialization UID (Java 14+); clears Serializable warnings
    @Serial
    private static final long serialVersionUID = 1L;

    // Structured fields read by GlobalExceptionHandler as RFC 9457 ProblemDetail properties
    private final UUID productId;
    private final String skuCode;
    private final int requestedQuantity;
    private final int availableQuantity;

    // Single canonical constructor — every field is guaranteed populated (zero null ambiguity)
    // Example message: "Insufficient stock for product 'SKU-101' (id=...): requested 5, available 2"
    public InsufficientStockException(UUID productId,
                                      String skuCode,
                                      int requestedQuantity,
                                      int availableQuantity) {
        super(String.format(
                "Insufficient stock for product '%s' (id=%s): requested %d, available %d",
                skuCode, productId, requestedQuantity, availableQuantity
        ));
        this.productId = productId;
        this.skuCode = skuCode;
        this.requestedQuantity = requestedQuantity;
        this.availableQuantity = availableQuantity;
    }
}
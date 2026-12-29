package com.orderpulse.common.exception;

import java.io.Serial;

/**
 * Shared domain-agnostic exception thrown when creating or updating a resource
 * violates a uniqueness rule (e.g., duplicate email/username/phone in
 * {@code user-service}, or duplicate SKU/category name/slug in {@code product-service}).
 *
 * <p>Intentionally pure Java with NO Spring annotations (such as {@code @ResponseStatus})
 * so {@code common-lib} stays lightweight and framework-agnostic. Each microservice's
 * {@code GlobalExceptionHandler} maps this exception to HTTP {@code 409 Conflict}
 * using RFC 9457 {@code ProblemDetail}.
 */
public class DuplicateResourceException extends RuntimeException {

    // Compile-time verified serialization UID (Java 14+); prevents InvalidClassException warnings
    @Serial
    private static final long serialVersionUID = 1L;

    // Preserves 100% compatibility with existing throws in user-service
    // Example: new DuplicateResourceException("Email already registered: badari@orderpulse.dev")
    public DuplicateResourceException(String message) {
        super(message);
    }

    // Standardizes 409 Conflict messages across product-service and upcoming services
    // Example: new DuplicateResourceException("Product", "skuCode", "SKU-101")
    //       -> "Product already exists with skuCode: 'SKU-101'"
    public DuplicateResourceException(String resourceName, String fieldName, Object fieldValue) {
        super(String.format("%s already exists with %s: '%s'", resourceName, fieldName, fieldValue));
    }
}
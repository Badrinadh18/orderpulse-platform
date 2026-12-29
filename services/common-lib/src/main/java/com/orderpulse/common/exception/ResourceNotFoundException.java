package com.orderpulse.common.exception;

/**
 * Shared domain-agnostic exception thrown when a requested resource cannot be found
 * (or is soft-deleted/hidden from the caller's scope).
 *
 * <p>Intentionally pure Java with NO Spring annotations (such as {@code @ResponseStatus})
 * so {@code common-lib} stays lightweight and framework-agnostic. Each microservice's
 * {@code GlobalExceptionHandler} maps this exception to HTTP {@code 404 Not Found}
 * using RFC 9457 {@code ProblemDetail}.
 */
public class ResourceNotFoundException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    // Preserves 100% compatibility with existing throws in user-service
    public ResourceNotFoundException(String message) {
        super(message);
    }

    // Standardizes 404 messages across product-service, order-service, payment-service, etc.
    // Example: new ResourceNotFoundException("Product", "skuCode", "SKU-101")
    //       -> "Product not found with skuCode: 'SKU-101'"
    public ResourceNotFoundException(String resourceName, String fieldName, Object fieldValue) {
        super(String.format("%s not found with %s: '%s'", resourceName, fieldName, fieldValue));
    }
}
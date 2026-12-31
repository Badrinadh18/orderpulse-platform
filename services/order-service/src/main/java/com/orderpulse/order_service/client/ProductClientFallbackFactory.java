package com.orderpulse.order_service.client;

import com.orderpulse.common.exception.ResourceNotFoundException;
import com.orderpulse.order_service.exception.InsufficientStockException;
import com.orderpulse.order_service.exception.ProductServiceUnavailableException;
import feign.RetryableException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.jsonwebtoken.JwtException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cloud.openfeign.FallbackFactory;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;

import java.util.UUID;
import java.util.concurrent.TimeoutException;

/**
 * Resilience4j-aware {@link FallbackFactory} for {@link ProductClient}.
 *
 * <p>Distinguishes legitimate {@code 4xx} business/auth rejections (which MUST bubble up
 * unchanged to {@code GlobalExceptionHandler}) from real infrastructure failures
 * (open circuit, timeout, network error, {@code 5xx}/{@code 429}), converting only the
 * latter into {@link ProductServiceUnavailableException} ({@code 503} + {@code Retry-After: 15}).</p>
 */
@Slf4j
@Component
public class ProductClientFallbackFactory implements FallbackFactory<ProductClient> {

    @Override
    public ProductClient create(Throwable cause) {
        return new ProductClient() {

            @Override
            public ProductSummary getProductById(UUID productId) {
                throw translateException("getProductById", cause);
            }

            @Override
            public ProductSummary getProductBySku(String skuCode) {
                throw translateException("getProductBySku", cause);
            }

            @Override
            public ProductSummary decrementStock(UUID productId,
                                                 StockUpdateRequest request,
                                                 String authorization) {
                throw translateException("decrementStock", cause);
            }

            @Override
            public ProductSummary incrementStock(UUID productId,
                                                 StockUpdateRequest request,
                                                 String authorization) {
                throw translateException("incrementStock", cause);
            }
        };
    }

    /**
     * Re-throws client/domain rejections directly; wraps outages and open circuits
     * in {@link ProductServiceUnavailableException} with safe client-facing messages.
     */
    private RuntimeException translateException(String operation, Throwable cause) {
        // 1. Preserve 4xx business & security errors decoded by FeignConfig.ProblemDetailErrorDecoder
        if (cause instanceof ResourceNotFoundException ex) {
            return ex;
        }
        if (cause instanceof InsufficientStockException ex) {
            return ex;
        }
        if (cause instanceof IllegalArgumentException ex) {
            return ex;
        }
        if (cause instanceof IllegalStateException ex) {
            return ex;
        }
        if (cause instanceof AccessDeniedException ex) {
            return ex;
        }
        if (cause instanceof JwtException ex) {
            return ex;
        }

        // 2. Preserve already-wrapped 5xx/429 failures from ProblemDetailErrorDecoder
        if (cause instanceof ProductServiceUnavailableException ex) {
            return ex;
        }

        // 3. Circuit breaker is OPEN — fail fast without noisy stack traces
        if (cause instanceof CallNotPermittedException) {
            log.warn("Circuit breaker OPEN for product-service [operation={}] — failing fast", operation);
            return new ProductServiceUnavailableException(
                    operation,
                    "product-service is temporarily unavailable. Please retry shortly.",
                    cause
            );
        }

        // 4. Resilience4j TimeLimiter timeout
        if (cause instanceof TimeoutException) {
            log.error("Timed out calling product-service [operation={}]", operation, cause);
            return new ProductServiceUnavailableException(
                    operation,
                    "product-service request timed out. Please retry shortly.",
                    cause
            );
        }

        // 5. Connection refused, DNS failure, socket timeout, or unexpected transport error
        if (cause instanceof RetryableException) {
            log.error("Network failure calling product-service [operation={}]: {}",
                    operation, cause.getMessage());
            return new ProductServiceUnavailableException(operation, null, cause);
        }

        log.error("Unexpected failure calling product-service [operation={}]", operation, cause);
        return new ProductServiceUnavailableException(operation, null, cause);
    }
}
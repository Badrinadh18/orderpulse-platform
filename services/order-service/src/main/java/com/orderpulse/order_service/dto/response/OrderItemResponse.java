package com.orderpulse.order_service.dto.response;

import com.orderpulse.order_service.entity.OrderItem;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * Immutable API snapshot of an {@link OrderItem}.
 *
 * <p>Reads exclusively {@code OrderItem}'s own scalar columns (never touches the
 * lazy {@code order} proxy), making it safe for both hydrated {@link OrderResponse}
 * lists and standalone {@code OrderItemRepository} queries.</p>
 */
public record OrderItemResponse(
        UUID id,
        UUID orderId,
        UUID productId,
        String skuCode,
        String productName,
        BigDecimal unitPrice,
        int quantity,
        BigDecimal lineTotal,
        Instant createdAt
) {
    public static OrderItemResponse from(OrderItem item) {
        return new OrderItemResponse(
                item.getId(),
                item.getOrder() != null ? item.getOrder().getId() : null,
                item.getProductId(),
                item.getSkuCode(),
                item.getProductName(),
                item.getUnitPrice(),
                item.getQuantity(),
                item.getLineTotal(),
                item.getCreatedAt()
        );
    }
}
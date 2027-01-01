package com.orderpulse.order_service.dto.response;

import com.orderpulse.order_service.entity.Order;
import com.orderpulse.order_service.entity.OrderStatus;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
/**
 * Full {@link Order} aggregate response including immutable line-item snapshots.
 *
 * <p><b>Fetch Guard:</b> Call {@link #from(Order)} only when {@code order.getItems()}
 * has already been fetched (via {@code OrderRepository.findWithItems*},
 * {@code findAllWithItemsByIdIn}, or within the persistence context right after saving).</p>
 */
public record OrderResponse(
        UUID id,
        String orderNumber,
        UUID userId,
        String userEmail,
        OrderStatus status,
        BigDecimal totalAmount,
        String currency,
        String shippingAddress,
        String notes,
        String paymentTransactionId,
        String failureReason,
        Long version,
        List<OrderItemResponse> items,
        Instant createdAt,
        Instant updatedAt
) {
    public static OrderResponse from(Order order) {
        List<OrderItemResponse> itemDtos = order.getItems().stream()
                .map(OrderItemResponse::from)
                .toList();
        return new OrderResponse(
                order.getId(),
                order.getOrderNumber(),
                order.getUserId(),
                order.getUserEmail(),
                order.getStatus(),
                order.getTotalAmount(),
                order.getCurrency(),
                order.getShippingAddress(),
                order.getNotes(),
                order.getPaymentTransactionId(),
                order.getFailureReason(),
                order.getVersion(),
                itemDtos,
                order.getCreatedAt(),
                order.getUpdatedAt()
        );
    }
}
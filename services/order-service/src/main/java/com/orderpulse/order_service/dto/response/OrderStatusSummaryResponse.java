package com.orderpulse.order_service.dto.response;

import com.orderpulse.order_service.entity.OrderStatus;

import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;

/**
 * Admin dashboard snapshot containing order counts grouped by {@link OrderStatus}.
 *
 * <p>Populated via {@code OrderRepository.countByStatus(OrderStatus)} so every
 * lifecycle state appears explicitly (including zero-count states).</p>
 */
public record OrderStatusSummaryResponse(
        Map<OrderStatus, Long> countsByStatus,
        long totalOrders
) {
    public OrderStatusSummaryResponse {
        EnumMap<OrderStatus, Long> copy = new EnumMap<>(OrderStatus.class);
        if (countsByStatus != null) {
            copy.putAll(countsByStatus);
        }
        countsByStatus = Collections.unmodifiableMap(copy);
    }
}
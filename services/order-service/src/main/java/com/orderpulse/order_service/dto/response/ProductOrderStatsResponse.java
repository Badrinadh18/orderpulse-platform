package com.orderpulse.order_service.dto.response;

import com.orderpulse.order_service.entity.OrderStatus;

import java.util.Collections;
import java.util.EnumSet;
import java.util.Set;
import java.util.UUID;

/**
 * Admin reverse-lookup metrics for a single catalog product ID.
 *
 * <p>Backed by {@code OrderItemRepository.existsByProductId(UUID)} and
 * {@code OrderItemRepository.sumQuantityByProductIdAndOrderStatuses(UUID, Collection)}.</p>
 */
public record ProductOrderStatsResponse(
        UUID productId,
        boolean hasOrders,
        long unitsOrdered,
        Set<OrderStatus> includedStatuses
) {
    public ProductOrderStatsResponse {
        includedStatuses = (includedStatuses == null || includedStatuses.isEmpty())
                ? Collections.emptySet()
                : Collections.unmodifiableSet(EnumSet.copyOf(includedStatuses));
    }
}
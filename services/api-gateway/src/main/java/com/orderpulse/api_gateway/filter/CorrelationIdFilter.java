package com.orderpulse.api_gateway.filter;

import com.orderpulse.common.constant.HeaderConstants;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.util.UUID;

// @Component registers this filter automatically in Spring Cloud Gateway's reactive filter chain.
@Component
public class CorrelationIdFilter implements GlobalFilter, Ordered {

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        // 1. Check if the incoming request already carries an X-Correlation-Id header.
        String correlationId = exchange.getRequest().getHeaders()
                .getFirst(HeaderConstants.CORRELATION_ID);

        // 2. If missing or blank, generate a fresh unique ID for this request.
        if (correlationId == null || correlationId.isBlank()) {
            correlationId = UUID.randomUUID().toString();
        }

        // 3. Effectively final variable so it can be used safely inside reactive code.
        String finalId = correlationId;

        // 4. Mutate (clone) the incoming request to add the header before forwarding downstream.
        ServerHttpRequest mutatedRequest = exchange.getRequest().mutate()
                .header(HeaderConstants.CORRELATION_ID, finalId)
                .build();

        // 5. Echo the same ID in the HTTP response header so the frontend/caller can report it on errors.
        exchange.getResponse().getHeaders().add(HeaderConstants.CORRELATION_ID, finalId);

        // 6. Pass the mutated exchange to the next filter/route in the reactive chain.
        return chain.filter(exchange.mutate().request(mutatedRequest).build());
    }

    @Override
    public int getOrder() {
        // Run this filter FIRST before routing, rate limiting, or logging filters.
        return Ordered.HIGHEST_PRECEDENCE;
    }
}
package com.orderpulse.common.event;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

// Java 21 'record' automatically creates constructor, getters, equals(), hashCode(), and toString().
// Using immutable records guarantees Kafka event payloads cannot be accidentally mutated in flight.
public record OrderCreatedEvent(
        UUID orderId,           // Primary identifier of the newly created order
        UUID userId,            // Customer who placed the order
        BigDecimal totalAmount, // Use BigDecimal (never double/float) for money to avoid rounding bugs
        String correlationId,   // Carried into Kafka so tracing stays unbroken across async boundaries
        Instant occurredAt      // UTC timestamp when the order was created
) {}
package com.orderpulse.order_service.event;

import com.orderpulse.common.event.KafkaTopics;
import com.orderpulse.common.event.OrderCancelledEvent;
import com.orderpulse.common.event.OrderConfirmedEvent;
import com.orderpulse.common.event.OrderCreatedEvent;
import com.orderpulse.common.event.OrderFulfillmentEvent;
import com.orderpulse.common.event.OrderItemEvent;
import com.orderpulse.common.event.OrderPaymentFailedEvent;
import com.orderpulse.order_service.entity.Order;
import com.orderpulse.order_service.entity.OrderItem;
import com.orderpulse.order_service.entity.OrderStatus;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Publishes OrderPulse domain events from {@code order-service} to Kafka strictly
 * <b>after</b> the surrounding database transaction commits.
 *
 * <p><b>Why after-commit publishing matters:</b></p>
 * <ul>
 *   <li>Kafka is not part of PostgreSQL's ACID transaction. Sending directly inside a
 *       {@code @Transactional} method lets rolled-back orders (e.g., constraint errors or
 *       {@code @Version} optimistic-lock conflicts) leak phantom events to
 *       {@code payment-service} and {@code notification-service}.</li>
 *   <li>Registering a {@link TransactionSynchronization#afterCommit()} callback ensures
 *       downstream services only observe committed state changes.</li>
 * </ul>
 *
 * <p><b>Why event snapshots are built before registering {@code afterCommit()}:</b></p>
 * <p>{@code Order.items} is {@code FetchType.LAZY} and {@code open-in-view} is
 * {@code false}. Once the transaction commits, the Hibernate session is closed. Building
 * the immutable {@code common-lib} event record eagerly on the caller's thread avoids
 * {@code LazyInitializationException} inside {@code afterCommit()}.</p>
 *
 * <p><b>Partition Ordering &amp; Serialization:</b></p>
 * <ul>
 *   <li>Every record uses {@code orderId.toString()} as its Kafka key so all lifecycle
 *       events for a given order land on the same partition in order.</li>
 *   <li>Uses the dedicated topic per event from {@link KafkaTopics} so producers can keep
 *       {@code spring.json.add.type.headers=false} (no Java class-name headers coupled to
 *       consumers).</li>
 * </ul>
 *
 * <p><b>Dual-Write Trade-Off (Outbox Path):</b></p>
 * <p>{@code afterCommit()} eliminates phantom events on DB rollback, though a JVM crash
 * or prolonged broker outage between DB commit and Kafka acknowledgment can still drop
 * an event. Failed sends are logged at {@code ERROR} level with {@code topic},
 * {@code key}, {@code orderNumber}, and {@code eventId} for reconciliation; swap
 * {@link #sendToKafka} to a transactional outbox table later if strict at-least-once
 * delivery is required.</p>
 *
 * <p><b>PII Note:</b> Log messages intentionally emit only {@code topic},
 * {@code partition}, {@code offset}, {@code orderNumber}, and {@code eventId} — never
 * {@code userEmail} or {@code shippingAddress}.</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OrderEventPublisher {

    /**
     * Auto-configured thread-safe Spring Kafka producer template
     * ({@code acks=all}, {@code enable.idempotence=true},
     * {@code spring.json.add.type.headers=false} via {@code config-repo/order-service.yml}).
     */
    private final KafkaTemplate<String, Object> kafkaTemplate;

    // ── Public Domain Event Methods ───────────────────────────────────────────

    /**
     * Publishes {@link OrderCreatedEvent} to {@link KafkaTopics#ORDER_CREATED} once the
     * newly persisted {@code PENDING} order commits.
     *
     * <p><b>Caller Guard:</b> {@code order.getItems()} must already be initialized
     * (either newly saved in the same persistence context or loaded via
     * {@code OrderRepository.findWithItems*}).</p>
     */
    public void publishOrderCreated(Order order) {
        UUID orderId = requireAssignedOrderId(order);
        requireStatus(order, OrderStatus.PENDING);

        UUID eventId = UUID.randomUUID();
        List<OrderItemEvent> itemEvents = order.getItems().stream()
                .map(this::toItemEvent)
                .toList();

        OrderCreatedEvent event = new OrderCreatedEvent(
                eventId,
                Instant.now(),
                orderId,
                order.getOrderNumber(),
                order.getUserId(),
                order.getUserEmail(),
                order.getTotalAmount(),
                order.getCurrency(),
                order.getShippingAddress(),
                itemEvents
        );

        publishAfterCommit(KafkaTopics.ORDER_CREATED, orderId.toString(), eventId,
                order.getOrderNumber(), event);
    }

    /**
     * Publishes {@link OrderConfirmedEvent} to {@link KafkaTopics#ORDER_CONFIRMED} after
     * {@code order.markConfirmed(...)} settles payment and commits.
     */
    public void publishOrderConfirmed(Order order) {
        UUID orderId = requireAssignedOrderId(order);
        requireStatus(order, OrderStatus.CONFIRMED);

        UUID eventId = UUID.randomUUID();
        OrderConfirmedEvent event = new OrderConfirmedEvent(
                eventId,
                Instant.now(),
                orderId,
                order.getOrderNumber(),
                order.getUserId(),
                order.getUserEmail(),
                order.getTotalAmount(),
                order.getCurrency(),
                order.getPaymentTransactionId()
        );

        publishAfterCommit(KafkaTopics.ORDER_CONFIRMED, orderId.toString(), eventId,
                order.getOrderNumber(), event);
    }

    /**
     * Publishes {@link OrderPaymentFailedEvent} to {@link KafkaTopics#ORDER_PAYMENT_FAILED}
     * after {@code order.markPaymentFailed(...)} commits.
     */
    public void publishOrderPaymentFailed(Order order) {
        UUID orderId = requireAssignedOrderId(order);
        requireStatus(order, OrderStatus.PAYMENT_FAILED);

        UUID eventId = UUID.randomUUID();
        OrderPaymentFailedEvent event = new OrderPaymentFailedEvent(
                eventId,
                Instant.now(),
                orderId,
                order.getOrderNumber(),
                order.getUserId(),
                order.getUserEmail(),
                order.getTotalAmount(),
                order.getCurrency(),
                order.getFailureReason()
        );

        publishAfterCommit(KafkaTopics.ORDER_PAYMENT_FAILED, orderId.toString(), eventId,
                order.getOrderNumber(), event);
    }

    /**
     * Publishes {@link OrderCancelledEvent} to {@link KafkaTopics#ORDER_CANCELLED} after
     * {@code order.markCancelled(...)} commits and reserved stock is restored.
     *
     * <p>Sets {@code refundRequired} from {@link OrderStatus#requiresRefundOnCancel()} so
     * {@code payment-service} refunds strictly when cancelling a previously
     * {@code CONFIRMED} order (in which case {@code order.getPaymentTransactionId()} is
     * preserved and validated by {@link OrderCancelledEvent}).</p>
     *
     * @param order          cancelled order aggregate
     * @param previousStatus lifecycle state captured immediately before calling
     *                       {@code order.markCancelled(...)} (must be cancellable)
     */
    public void publishOrderCancelled(Order order, OrderStatus previousStatus) {
        UUID orderId = requireAssignedOrderId(order);
        requireStatus(order, OrderStatus.CANCELLED);
        Objects.requireNonNull(previousStatus, "previousStatus must not be null");

        if (!previousStatus.isCancellable()) {
            throw new IllegalArgumentException(
                    "previousStatus must be cancellable to publish OrderCancelledEvent; got "
                            + previousStatus);
        }

        UUID eventId = UUID.randomUUID();
        OrderCancelledEvent event = new OrderCancelledEvent(
                eventId,
                Instant.now(),
                orderId,
                order.getOrderNumber(),
                order.getUserId(),
                order.getUserEmail(),
                order.getTotalAmount(),
                order.getCurrency(),
                previousStatus.name(),
                previousStatus.requiresRefundOnCancel(),
                order.getPaymentTransactionId(),
                order.getFailureReason()
        );

        publishAfterCommit(KafkaTopics.ORDER_CANCELLED, orderId.toString(), eventId,
                order.getOrderNumber(), event);
    }

    /**
     * Publishes {@link OrderFulfillmentEvent} ({@code status = "SHIPPED"}) to
     * {@link KafkaTopics#ORDER_SHIPPED} after {@code order.markShipped()} commits.
     */
    public void publishOrderShipped(Order order) {
        publishFulfillmentEvent(order, KafkaTopics.ORDER_SHIPPED, OrderStatus.SHIPPED);
    }

    /**
     * Publishes {@link OrderFulfillmentEvent} ({@code status = "DELIVERED"}) to
     * {@link KafkaTopics#ORDER_DELIVERED} after {@code order.markDelivered()} commits.
     */
    public void publishOrderDelivered(Order order) {
        publishFulfillmentEvent(order, KafkaTopics.ORDER_DELIVERED, OrderStatus.DELIVERED);
    }

    // ── Internal Event Mapping & Guard Helpers ────────────────────────────────

    /**
     * Shared builder/dispatcher for {@code SHIPPED} and {@code DELIVERED} milestone events.
     */
    private void publishFulfillmentEvent(Order order, String topic, OrderStatus expectedStatus) {
        UUID orderId = requireAssignedOrderId(order);
        requireStatus(order, expectedStatus);

        UUID eventId = UUID.randomUUID();
        OrderFulfillmentEvent event = new OrderFulfillmentEvent(
                eventId,
                Instant.now(),
                orderId,
                order.getOrderNumber(),
                order.getUserId(),
                order.getUserEmail(),
                expectedStatus.name()
        );

        publishAfterCommit(topic, orderId.toString(), eventId, order.getOrderNumber(), event);
    }

    /**
     * Maps a JPA {@link OrderItem} entity snapshot into its decoupled {@code common-lib}
     * {@link OrderItemEvent} record.
     */
    private OrderItemEvent toItemEvent(OrderItem item) {
        Objects.requireNonNull(item, "OrderItem must not be null");
        return new OrderItemEvent(
                item.getProductId(),
                item.getSkuCode(),
                item.getProductName(),
                item.getUnitPrice(),
                item.getQuantity(),
                item.getLineTotal()
        );
    }

    /**
     * Fails fast if called with a null or transient (unpersisted) {@link Order} lacking
     * a generated UUID (required as the Kafka partition key).
     */
    private UUID requireAssignedOrderId(Order order) {
        Objects.requireNonNull(order, "order must not be null");
        return Objects.requireNonNull(
                order.getId(), "order.id must be assigned before publishing a domain event");
    }

    /**
     * Prevents accidentally emitting a lifecycle event before the aggregate transitioned
     * into the matching {@link OrderStatus}.
     */
    private void requireStatus(Order order, OrderStatus expectedStatus) {
        if (order.getStatus() != expectedStatus) {
            throw new IllegalStateException(
                    "Cannot publish event for status " + expectedStatus
                            + " while order " + order.getOrderNumber()
                            + " is in status " + order.getStatus());
        }
    }

    // ── Transaction Synchronization & Kafka Dispatch ────────────────────────────

    /**
     * Defers broker dispatch until the current database transaction commits.
     * Falls back to immediate dispatch when invoked outside an active transaction
     * (e.g., standalone unit tests).
     */
    private void publishAfterCommit(String topic,
                                    String key,
                                    UUID eventId,
                                    String orderNumber,
                                    Object payload) {
        if (TransactionSynchronizationManager.isActualTransactionActive()
                && TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    sendToKafka(topic, key, eventId, orderNumber, payload);
                }
            });
            log.debug("Registered after-commit Kafka event [topic={}, orderNumber={}, eventId={}]",
                    topic, orderNumber, eventId);
        } else {
            sendToKafka(topic, key, eventId, orderNumber, payload);
        }
    }

    /**
     * Asynchronously dispatches the record via {@link KafkaTemplate} and logs broker
     * acknowledgment metadata or failure diagnostics.
     *
     * <p>Catches synchronous {@link RuntimeException}s (e.g., serialization error or
     * unreachable metadata fetch) so an {@code afterCommit()} hook never throws after
     * PostgreSQL has already committed the order.</p>
     */
    private void sendToKafka(String topic,
                             String key,
                             UUID eventId,
                             String orderNumber,
                             Object payload) {
        try {
            kafkaTemplate.send(topic, key, payload)
                    .whenComplete((SendResult<String, Object> result, Throwable ex) -> {
                        if (ex != null) {
                            log.error(
                                    "Failed to publish Kafka event [topic={}, key={}, orderNumber={}, eventId={}]: {}",
                                    topic, key, orderNumber, eventId, ex.getMessage(), ex);
                            return;
                        }
                        if (result != null && result.getRecordMetadata() != null) {
                            RecordMetadata meta = result.getRecordMetadata();
                            log.info(
                                    "Published Kafka event [topic={}, partition={}, offset={}, orderNumber={}, eventId={}]",
                                    meta.topic(), meta.partition(), meta.offset(), orderNumber, eventId);
                        } else {
                            log.info(
                                    "Published Kafka event [topic={}, key={}, orderNumber={}, eventId={}]",
                                    topic, key, orderNumber, eventId);
                        }
                    });
        } catch (RuntimeException ex) {
            log.error(
                    "Synchronous error dispatching Kafka event [topic={}, key={}, orderNumber={}, eventId={}]: {}",
                    topic, key, orderNumber, eventId, ex.getMessage(), ex);
        }
    }
}
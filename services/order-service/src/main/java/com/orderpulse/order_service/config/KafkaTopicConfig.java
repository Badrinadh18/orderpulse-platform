package com.orderpulse.order_service.config;

import com.orderpulse.common.event.KafkaTopics;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.config.TopicConfig;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

/**
 * Declares Kafka topics owned exclusively by {@code order-service} so Spring Kafka's
 * {@code KafkaAdmin} provisions them automatically on startup.
 *
 * <p><b>Topic Ownership Boundary:</b></p>
 * <ul>
 *   <li>Only the six {@code order.*} topics published by {@code order-service} are
 *       declared here. {@code payment.completed} and {@code payment.failed} belong to
 *       {@code payment-service} and will be declared there so two services never
 *       compete with conflicting partition or replica settings.</li>
 *   <li>Because producers set {@code spring.json.add.type.headers=false}, each event
 *       type uses its own dedicated topic with a uniform JSON schema.</li>
 * </ul>
 *
 * <p><b>Local vs. Multi-Broker Configuration:</b></p>
 * <ul>
 *   <li>Defaults ({@code partitions=3}, {@code replicas=1}, {@code min-insync-replicas=1})
 *       work out of the box against the single-broker local Docker Compose Kafka
 *       instance without requiring extra YAML entries.</li>
 *   <li>Override via {@code config-repo/order-service.yml} or environment variables in
 *       production clusters (for example, {@code partitions=6}, {@code replicas=3},
 *       {@code min-insync-replicas=2}) to match {@code acks: all} durability guarantees.</li>
 * </ul>
 *
 * <p><b>Operational Notes:</b></p>
 * <ul>
 *   <li>Three partitions allow up to three concurrent consumer instances per consumer
 *       group while keeping all lifecycle events for a single order ordered when
 *       published with {@code orderId.toString()} as the Kafka record key.</li>
 *   <li>{@code KafkaAdmin} creates missing topics and can increase partition counts on
 *       existing topics, but Kafka does not support reducing partitions after creation
 *       and {@code min.insync.replicas} changes on pre-existing topics require broker
 *       admin tooling.</li>
 * </ul>
 */
@Slf4j
@Configuration
public class KafkaTopicConfig {

    private final int partitions;
    private final int replicas;
    private final int minInSyncReplicas;

    /**
     * Binds optional topic-sizing properties and fails fast at startup if any value
     * violates Kafka broker constraints.
     *
     * @param partitions        number of partitions per topic (must be {@code >= 1})
     * @param replicas          replication factor per topic ({@code 1..Short.MAX_VALUE})
     * @param minInSyncReplicas minimum in-sync replicas required for {@code acks=all}
     *                          writes ({@code 1..replicas})
     */
    public KafkaTopicConfig(
            @Value("${kafka.topics.partitions:3}") int partitions,
            @Value("${kafka.topics.replicas:1}") int replicas,
            @Value("${kafka.topics.min-insync-replicas:1}") int minInSyncReplicas) {
        if (partitions < 1) {
            throw new IllegalArgumentException(
                    "kafka.topics.partitions must be at least 1; got " + partitions);
        }
        // Kafka's NewTopic stores replicationFactor as a signed 16-bit short internally
        if (replicas < 1 || replicas > Short.MAX_VALUE) {
            throw new IllegalArgumentException(
                    "kafka.topics.replicas must be between 1 and " + Short.MAX_VALUE
                            + "; got " + replicas);
        }
        if (minInSyncReplicas < 1 || minInSyncReplicas > replicas) {
            throw new IllegalArgumentException(
                    "kafka.topics.min-insync-replicas must be between 1 and kafka.topics.replicas ("
                            + replicas + "); got " + minInSyncReplicas);
        }

        this.partitions = partitions;
        this.replicas = replicas;
        this.minInSyncReplicas = minInSyncReplicas;

        log.info("Configured Kafka topic defaults for order-service [partitions={}, replicas={}, minInSyncReplicas={}]",
                this.partitions, this.replicas, this.minInSyncReplicas);
    }

    // ── Topics Owned & Published by order-service ─────────────────────────────

    /**
     * Carries {@code OrderCreatedEvent} payloads after a {@code PENDING} order commits.
     * Consumers: {@code payment-service}, {@code notification-service}.
     */
    @Bean
    public NewTopic orderCreatedTopic() {
        return buildTopic(KafkaTopics.ORDER_CREATED);
    }

    /**
     * Carries {@code OrderConfirmedEvent} payloads once payment settles.
     * Consumer: {@code notification-service}.
     */
    @Bean
    public NewTopic orderConfirmedTopic() {
        return buildTopic(KafkaTopics.ORDER_CONFIRMED);
    }

    /**
     * Carries {@code OrderPaymentFailedEvent} payloads when payment fails or times out.
     * Consumer: {@code notification-service}.
     */
    @Bean
    public NewTopic orderPaymentFailedTopic() {
        return buildTopic(KafkaTopics.ORDER_PAYMENT_FAILED);
    }

    /**
     * Carries {@code OrderCancelledEvent} payloads after cancellation and stock restoration.
     * Consumers: {@code payment-service} (refund when {@code refundRequired=true}),
     * {@code notification-service}.
     */
    @Bean
    public NewTopic orderCancelledTopic() {
        return buildTopic(KafkaTopics.ORDER_CANCELLED);
    }

    /**
     * Carries {@code OrderFulfillmentEvent} payloads ({@code status = "SHIPPED"}).
     * Consumer: {@code notification-service}.
     */
    @Bean
    public NewTopic orderShippedTopic() {
        return buildTopic(KafkaTopics.ORDER_SHIPPED);
    }

    /**
     * Carries {@code OrderFulfillmentEvent} payloads ({@code status = "DELIVERED"}).
     * Consumer: {@code notification-service}.
     */
    @Bean
    public NewTopic orderDeliveredTopic() {
        return buildTopic(KafkaTopics.ORDER_DELIVERED);
    }

    // ── Helper ────────────────────────────────────────────────────────────────

    /**
     * Builds a topic definition using shared partition, replica, and
     * {@code min.insync.replicas} settings so all {@code order.*} topics behave
     * uniformly with {@code acks: all} and {@code enable.idempotence: true}.
     */
    private NewTopic buildTopic(String topicName) {
        return TopicBuilder.name(topicName)
                .partitions(partitions)
                .replicas(replicas)
                .config(TopicConfig.MIN_IN_SYNC_REPLICAS_CONFIG, String.valueOf(minInSyncReplicas))
                .build();
    }
}
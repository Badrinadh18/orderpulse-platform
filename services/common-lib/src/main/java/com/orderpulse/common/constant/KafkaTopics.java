package com.orderpulse.common.constant;

public final class KafkaTopics {

    private KafkaTopics() {}

    // Main topic where order-service publishes OrderCreated / OrderCancelled events.
    public static final String ORDER_EVENTS = "order.events";

    // Dead Letter Topic (DLT): messages that fail processing after retries land here for inspection.
    public static final String ORDER_EVENTS_DLT = "order.events.DLT";

    // Main topic where payment-service publishes PaymentCompleted / PaymentFailed events.
    public static final String PAYMENT_EVENTS = "payment.events";

    // Dead Letter Topic for failed payment events.
    public static final String PAYMENT_EVENTS_DLT = "payment.events.DLT";
}
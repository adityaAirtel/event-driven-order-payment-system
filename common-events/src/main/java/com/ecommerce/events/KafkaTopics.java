package com.ecommerce.events;

/**
 * Centralized Kafka topic names and shared header keys used across services.
 */
public final class KafkaTopics {

    private KafkaTopics() {
    }

    public static final String ORDERS_CREATED = "orders.created";
    public static final String INVENTORY_EVENTS = "inventory.events";
    public static final String PAYMENT_EVENTS = "payment.events";

    public static final String CORRELATION_ID_HEADER = "X-Correlation-Id";
}

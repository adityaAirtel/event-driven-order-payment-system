package com.ecommerce.order.kafka;

import com.ecommerce.events.InventoryReservationFailedEvent;
import com.ecommerce.events.InventoryReservedEvent;
import com.ecommerce.events.KafkaTopics;
import com.ecommerce.order.service.OrderService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaHandler;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

@Component
@KafkaListener(topics = KafkaTopics.INVENTORY_EVENTS, groupId = "order-service-group")
public class OrderInventoryEventListener {

    private static final Logger log = LoggerFactory.getLogger(OrderInventoryEventListener.class);

    private final OrderService orderService;

    public OrderInventoryEventListener(OrderService orderService) {
        this.orderService = orderService;
    }

    @KafkaHandler
    public void onInventoryReserved(InventoryReservedEvent event) {
        log.info("Inventory reserved for order {}; awaiting payment completion", event.orderId());
    }

    @KafkaHandler
    public void onInventoryReservationFailed(InventoryReservationFailedEvent event) {
        log.warn("Inventory reservation failed for order {}: {}", event.orderId(), event.reason());
        orderService.cancelOrder(event.orderId(), event.reason());
    }
}

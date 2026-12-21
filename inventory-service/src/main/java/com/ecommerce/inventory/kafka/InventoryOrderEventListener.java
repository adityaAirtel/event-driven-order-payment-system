package com.ecommerce.inventory.kafka;

import com.ecommerce.events.KafkaTopics;
import com.ecommerce.events.OrderCreatedEvent;
import com.ecommerce.inventory.service.InventoryReservationService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

@Component
public class InventoryOrderEventListener {

    private static final Logger log = LoggerFactory.getLogger(InventoryOrderEventListener.class);

    private final InventoryReservationService reservationService;

    public InventoryOrderEventListener(InventoryReservationService reservationService) {
        this.reservationService = reservationService;
    }

    @KafkaListener(topics = KafkaTopics.ORDERS_CREATED, groupId = "inventory-service-group")
    public void onOrderCreated(OrderCreatedEvent event) {
        log.info("Received OrderCreatedEvent for order {}", event.orderId());
        reservationService.reserveStock(event);
    }
}

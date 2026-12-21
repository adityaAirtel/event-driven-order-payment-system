package com.ecommerce.inventory.kafka;

import com.ecommerce.events.KafkaTopics;
import com.ecommerce.events.PaymentFailedEvent;
import com.ecommerce.events.PaymentSucceededEvent;
import com.ecommerce.inventory.service.InventoryReservationService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaHandler;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

@Component
@KafkaListener(topics = KafkaTopics.PAYMENT_EVENTS, groupId = "inventory-service-group")
public class InventoryPaymentEventListener {

    private static final Logger log = LoggerFactory.getLogger(InventoryPaymentEventListener.class);

    private final InventoryReservationService reservationService;

    public InventoryPaymentEventListener(InventoryReservationService reservationService) {
        this.reservationService = reservationService;
    }

    @KafkaHandler
    public void onPaymentSucceeded(PaymentSucceededEvent event) {
        log.info("Received PaymentSucceededEvent for order {}", event.orderId());
        reservationService.confirmReservation(event);
    }

    @KafkaHandler
    public void onPaymentFailed(PaymentFailedEvent event) {
        log.info("Received PaymentFailedEvent for order {}; triggering Saga rollback", event.orderId());
        reservationService.releaseReservation(event);
    }
}

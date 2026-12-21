package com.ecommerce.payment.kafka;

import com.ecommerce.events.InventoryReservationFailedEvent;
import com.ecommerce.events.InventoryReservedEvent;
import com.ecommerce.events.KafkaTopics;
import com.ecommerce.payment.service.PaymentProcessingService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaHandler;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

@Component
@KafkaListener(topics = KafkaTopics.INVENTORY_EVENTS, groupId = "payment-service-group")
public class PaymentInventoryEventListener {

    private static final Logger log = LoggerFactory.getLogger(PaymentInventoryEventListener.class);

    private final PaymentProcessingService paymentService;

    public PaymentInventoryEventListener(PaymentProcessingService paymentService) {
        this.paymentService = paymentService;
    }

    @KafkaHandler
    public void onInventoryReserved(InventoryReservedEvent event) {
        log.info("Received InventoryReservedEvent for order {}; processing payment", event.orderId());
        paymentService.processPayment(event);
    }

    @KafkaHandler
    public void onInventoryReservationFailed(InventoryReservationFailedEvent event) {
        log.info("Ignoring InventoryReservationFailedEvent for order {} (no payment required)", event.orderId());
    }
}

package com.ecommerce.order.kafka;

import com.ecommerce.events.KafkaTopics;
import com.ecommerce.events.PaymentFailedEvent;
import com.ecommerce.events.PaymentSucceededEvent;
import com.ecommerce.order.service.OrderService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaHandler;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

@Component
@KafkaListener(topics = KafkaTopics.PAYMENT_EVENTS, groupId = "order-service-group")
public class OrderPaymentEventListener {

    private static final Logger log = LoggerFactory.getLogger(OrderPaymentEventListener.class);

    private final OrderService orderService;

    public OrderPaymentEventListener(OrderService orderService) {
        this.orderService = orderService;
    }

    @KafkaHandler
    public void onPaymentSucceeded(PaymentSucceededEvent event) {
        log.info("Payment succeeded for order {}; confirming order", event.orderId());
        orderService.confirmOrder(event.orderId());
    }

    @KafkaHandler
    public void onPaymentFailed(PaymentFailedEvent event) {
        log.warn("Payment failed for order {}; cancelling order: {}", event.orderId(), event.reason());
        orderService.cancelOrder(event.orderId(), event.reason());
    }
}

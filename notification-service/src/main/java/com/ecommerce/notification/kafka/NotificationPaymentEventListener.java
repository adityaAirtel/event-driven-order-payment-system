package com.ecommerce.notification.kafka;

import com.ecommerce.events.KafkaTopics;
import com.ecommerce.events.PaymentFailedEvent;
import com.ecommerce.events.PaymentSucceededEvent;
import com.ecommerce.notification.service.NotificationService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.DltHandler;
import org.springframework.kafka.annotation.KafkaHandler;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.annotation.RetryableTopic;
import org.springframework.kafka.support.KafkaHeaders;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.retry.annotation.Backoff;
import org.springframework.stereotype.Component;

@Component
@RetryableTopic(
        attempts = "3",
        backoff = @Backoff(delay = 1000, multiplier = 2.0),
        autoCreateTopics = "true",
        retryTopicSuffix = "-retry",
        dltTopicSuffix = ".DLT"
)
@KafkaListener(topics = KafkaTopics.PAYMENT_EVENTS, groupId = "notification-service-group")
public class NotificationPaymentEventListener {

    private static final Logger log = LoggerFactory.getLogger(NotificationPaymentEventListener.class);

    private final NotificationService notificationService;

    public NotificationPaymentEventListener(NotificationService notificationService) {
        this.notificationService = notificationService;
    }

    @KafkaHandler
    public void onPaymentSucceeded(PaymentSucceededEvent event) {
        notificationService.sendOrderConfirmed(event);
    }

    @KafkaHandler
    public void onPaymentFailed(PaymentFailedEvent event) {
        notificationService.sendPaymentFailed(event);
    }

    @DltHandler
    public void handleDlt(Object payload, @Header(KafkaHeaders.RECEIVED_TOPIC) String topic) {
        log.error("[DLT] Payment notification exhausted retries on topic={} payload={}", topic, payload);
    }
}

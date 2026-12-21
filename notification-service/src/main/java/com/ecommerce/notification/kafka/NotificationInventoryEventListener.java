package com.ecommerce.notification.kafka;

import com.ecommerce.events.InventoryReservationFailedEvent;
import com.ecommerce.events.InventoryReservedEvent;
import com.ecommerce.events.KafkaTopics;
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
@KafkaListener(topics = KafkaTopics.INVENTORY_EVENTS, groupId = "notification-service-group")
public class NotificationInventoryEventListener {

    private static final Logger log = LoggerFactory.getLogger(NotificationInventoryEventListener.class);

    private final NotificationService notificationService;

    public NotificationInventoryEventListener(NotificationService notificationService) {
        this.notificationService = notificationService;
    }

    @KafkaHandler
    public void onInventoryReserved(InventoryReservedEvent event) {
        log.debug("Ignoring InventoryReservedEvent for order {} (wait for final payment outcome)", event.orderId());
    }

    @KafkaHandler
    public void onInventoryReservationFailed(InventoryReservationFailedEvent event) {
        notificationService.sendInventoryFailed(event);
    }

    @DltHandler
    public void handleDlt(Object payload, @Header(KafkaHeaders.RECEIVED_TOPIC) String topic) {
        log.error("[DLT] Inventory notification exhausted retries on topic={} payload={}", topic, payload);
    }
}

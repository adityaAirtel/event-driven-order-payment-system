package com.ecommerce.notification.service;

import com.ecommerce.events.InventoryReservationFailedEvent;
import com.ecommerce.events.PaymentFailedEvent;
import com.ecommerce.events.PaymentSucceededEvent;
import com.ecommerce.notification.dto.NotificationResponse;
import com.ecommerce.notification.entity.NotificationLog;
import com.ecommerce.notification.entity.NotificationStatus;
import com.ecommerce.notification.entity.NotificationType;
import com.ecommerce.notification.repository.NotificationLogRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

@Service
public class NotificationService {

    private static final Logger log = LoggerFactory.getLogger(NotificationService.class);
    private static final int MAX_MESSAGE_LENGTH = 500;

    private final NotificationLogRepository repository;

    public NotificationService(NotificationLogRepository repository) {
        this.repository = repository;
    }

    @Transactional
    public void sendOrderConfirmed(PaymentSucceededEvent event) {
        String message = "Order " + event.orderId() + " confirmed! Payment of $" + event.amount() + " succeeded.";
        saveIfNotExists(event.eventId(), event.orderId(), event.userId(),
                NotificationType.ORDER_CONFIRMED, NotificationStatus.SENT, message);
    }

    @Transactional
    public void sendPaymentFailed(PaymentFailedEvent event) {
        String message = "Order " + event.orderId() + " cancelled due to payment failure: " + event.reason();
        saveIfNotExists(event.eventId(), event.orderId(), event.userId(),
                NotificationType.ORDER_CANCELLED_PAYMENT_FAILED, NotificationStatus.SENT, message);
    }

    @Transactional
    public void sendInventoryFailed(InventoryReservationFailedEvent event) {
        String message = "Order " + event.orderId() + " cancelled because stock was unavailable: " + event.reason();
        saveIfNotExists(event.eventId(), event.orderId(), event.userId(),
                NotificationType.ORDER_CANCELLED_OUT_OF_STOCK, NotificationStatus.SENT, message);
    }

    private void saveIfNotExists(
            UUID eventId,
            UUID orderId,
            UUID userId,
            NotificationType type,
            NotificationStatus status,
            String message
    ) {
        Objects.requireNonNull(eventId, "eventId must not be null");
        Objects.requireNonNull(orderId, "orderId must not be null");
        Objects.requireNonNull(userId, "userId must not be null");

        if (repository.existsByEventId(eventId)) {
            log.info("Duplicate notification event {} for order {}; skipping", eventId, orderId);
            return;
        }

        String safeMessage = message.length() <= MAX_MESSAGE_LENGTH
                ? message
                : message.substring(0, MAX_MESSAGE_LENGTH - 3) + "...";

        try {
            NotificationLog saved = repository.saveAndFlush(
                    new NotificationLog(eventId, orderId, userId, type, status, safeMessage)
            );
            log.info("[NOTIFICATION SENT] user={} order={} type={} message=\"{}\"",
                    saved.getUserId(), saved.getOrderId(), saved.getType(), saved.getMessage());
        } catch (DataIntegrityViolationException ex) {
            if (repository.existsByEventId(eventId)) {
                log.info("Concurrent duplicate notification event {} for order {}; skipping", eventId, orderId);
                return;
            }
            throw ex;
        }
    }

    @Transactional(readOnly = true)
    public List<NotificationResponse> getNotifications(UUID orderId, UUID userId) {
        List<NotificationLog> logs;
        if (orderId != null) {
            logs = repository.findByOrderIdOrderBySentAtDesc(orderId);
        } else if (userId != null) {
            logs = repository.findByUserIdOrderBySentAtDesc(userId);
        } else {
            logs = repository.findAllByOrderBySentAtDesc();
        }
        return logs.stream().map(NotificationResponse::from).toList();
    }
}

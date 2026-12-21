package com.ecommerce.notification.dto;

import com.ecommerce.notification.entity.NotificationLog;
import com.ecommerce.notification.entity.NotificationStatus;
import com.ecommerce.notification.entity.NotificationType;

import java.time.Instant;
import java.util.UUID;

public record NotificationResponse(
        UUID id,
        UUID eventId,
        UUID orderId,
        UUID userId,
        NotificationType type,
        NotificationStatus status,
        String message,
        Instant sentAt
) {
    public static NotificationResponse from(NotificationLog logEntry) {
        return new NotificationResponse(
                logEntry.getId(),
                logEntry.getEventId(),
                logEntry.getOrderId(),
                logEntry.getUserId(),
                logEntry.getType(),
                logEntry.getStatus(),
                logEntry.getMessage(),
                logEntry.getSentAt()
        );
    }
}

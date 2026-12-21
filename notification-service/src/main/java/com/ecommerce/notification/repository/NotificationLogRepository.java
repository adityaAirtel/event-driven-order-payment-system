package com.ecommerce.notification.repository;

import com.ecommerce.notification.entity.NotificationLog;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface NotificationLogRepository extends JpaRepository<NotificationLog, UUID> {

    boolean existsByEventId(UUID eventId);

    List<NotificationLog> findByOrderIdOrderBySentAtDesc(UUID orderId);

    List<NotificationLog> findByUserIdOrderBySentAtDesc(UUID userId);

    List<NotificationLog> findAllByOrderBySentAtDesc();
}

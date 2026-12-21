package com.ecommerce.notification.controller;

import com.ecommerce.notification.dto.NotificationResponse;
import com.ecommerce.notification.service.NotificationService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/notifications")
@Tag(name = "Notifications", description = "Inspect delivered order notifications and audit logs")
public class NotificationController {

    private final NotificationService notificationService;

    public NotificationController(NotificationService notificationService) {
        this.notificationService = notificationService;
    }

    @GetMapping
    @Operation(summary = "List notifications, optionally filtered by orderId or userId")
    public List<NotificationResponse> getNotifications(
            @RequestParam(required = false) UUID orderId,
            @RequestParam(required = false) UUID userId
    ) {
        return notificationService.getNotifications(orderId, userId);
    }

    @GetMapping("/order/{orderId}")
    @Operation(summary = "List all notifications sent for a specific order ID")
    public List<NotificationResponse> getByOrderId(@PathVariable UUID orderId) {
        return notificationService.getNotifications(orderId, null);
    }
}

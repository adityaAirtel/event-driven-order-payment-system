package com.ecommerce.events;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Published by Payment Service on failure so Inventory can release reserved stock (Saga compensation).
 */
public record PaymentFailedEvent(
        UUID eventId,
        UUID orderId,
        UUID userId,
        BigDecimal amount,
        List<OrderItemDto> items,
        String reason,
        Instant occurredAt
) {
}

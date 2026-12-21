package com.ecommerce.events;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Published by Order Service when a new order is persisted in PENDING state.
 */
public record OrderCreatedEvent(
        UUID eventId,
        UUID orderId,
        UUID userId,
        BigDecimal totalAmount,
        String idempotencyKey,
        List<OrderItemDto> items,
        Instant occurredAt
) {
}

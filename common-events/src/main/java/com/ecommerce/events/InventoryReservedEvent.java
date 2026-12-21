package com.ecommerce.events;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Published by Inventory Service once stock for all order items is reserved.
 */
public record InventoryReservedEvent(
        UUID eventId,
        UUID orderId,
        UUID userId,
        BigDecimal totalAmount,
        String idempotencyKey,
        List<OrderItemDto> items,
        Instant occurredAt
) {
}

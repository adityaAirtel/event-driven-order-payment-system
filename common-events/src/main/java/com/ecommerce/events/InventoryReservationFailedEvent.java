package com.ecommerce.events;

import java.time.Instant;
import java.util.UUID;

/**
 * Published by Inventory Service when requested stock is unavailable or locked out.
 */
public record InventoryReservationFailedEvent(
        UUID eventId,
        UUID orderId,
        UUID userId,
        String reason,
        Instant occurredAt
) {
}

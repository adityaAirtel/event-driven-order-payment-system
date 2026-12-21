package com.ecommerce.events;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * Published by Payment Service when payment succeeds idempotently.
 */
public record PaymentSucceededEvent(
        UUID eventId,
        UUID orderId,
        UUID paymentId,
        UUID userId,
        BigDecimal amount,
        Instant occurredAt
) {
}

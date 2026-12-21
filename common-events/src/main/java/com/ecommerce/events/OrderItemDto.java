package com.ecommerce.events;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * Line item carried inside order, inventory, and payment Saga events.
 */
public record OrderItemDto(
        UUID productId,
        int quantity,
        BigDecimal unitPrice
) {
}

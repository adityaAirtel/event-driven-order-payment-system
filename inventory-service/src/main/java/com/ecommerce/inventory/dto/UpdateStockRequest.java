package com.ecommerce.inventory.dto;

import jakarta.validation.constraints.Min;

public record UpdateStockRequest(
        @Min(value = 1, message = "Additional stock must be at least 1")
        int additionalStock
) {
}

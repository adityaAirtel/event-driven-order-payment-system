package com.ecommerce.inventory.dto;

import com.ecommerce.inventory.entity.Product;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record ProductResponse(
        UUID id,
        String sku,
        String name,
        BigDecimal price,
        int availableStock,
        int reservedStock,
        Long version,
        Instant updatedAt
) {
    public static ProductResponse from(Product product) {
        return new ProductResponse(
                product.getId(),
                product.getSku(),
                product.getName(),
                product.getPrice(),
                product.getAvailableStock(),
                product.getReservedStock(),
                product.getVersion(),
                product.getUpdatedAt()
        );
    }
}

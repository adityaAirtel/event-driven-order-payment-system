package com.ecommerce.inventory.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "products")
public class Product {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(nullable = false, unique = true, length = 64)
    private String sku;

    @Column(nullable = false, length = 150)
    private String name;

    @Column(nullable = false, precision = 12, scale = 2)
    private BigDecimal price;

    @Column(name = "available_stock", nullable = false)
    private int availableStock;

    @Column(name = "reserved_stock", nullable = false)
    private int reservedStock;

    /**
     * Optimistic lock version column: prevents concurrent checkouts from overselling.
     */
    @Version
    private Long version;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected Product() {
    }

    public Product(String sku, String name, BigDecimal price, int availableStock) {
        if (price == null || price.signum() <= 0) {
            throw new IllegalArgumentException("Product price must be positive");
        }
        if (availableStock < 0) {
            throw new IllegalArgumentException("Initial available stock cannot be negative");
        }
        this.sku = sku;
        this.name = name;
        this.price = price;
        this.availableStock = availableStock;
        this.reservedStock = 0;
    }

    @PrePersist
    void onCreate() {
        Instant now = Instant.now();
        this.createdAt = now;
        this.updatedAt = now;
    }

    @PreUpdate
    void onUpdate() {
        this.updatedAt = Instant.now();
    }

    public void reserve(int quantity) {
        if (quantity <= 0) {
            throw new IllegalArgumentException("Quantity must be positive");
        }
        if (this.availableStock < quantity) {
            throw new IllegalStateException("Insufficient stock for product " + this.sku);
        }
        this.availableStock -= quantity;
        this.reservedStock = Math.addExact(this.reservedStock, quantity);
    }

    public void confirmReserved(int quantity) {
        if (quantity <= 0 || this.reservedStock < quantity) {
            throw new IllegalStateException("Invalid reserved stock confirmation for product " + this.sku);
        }
        this.reservedStock -= quantity;
    }

    public void releaseReserved(int quantity) {
        if (quantity <= 0 || this.reservedStock < quantity) {
            throw new IllegalStateException("Invalid reserved stock release for product " + this.sku);
        }
        this.reservedStock -= quantity;
        this.availableStock = Math.addExact(this.availableStock, quantity);
    }

    public void addAvailableStock(int quantity) {
        if (quantity <= 0) {
            throw new IllegalArgumentException("Additional stock must be positive");
        }
        this.availableStock = Math.addExact(this.availableStock, quantity);
    }

    public UUID getId() {
        return id;
    }

    public String getSku() {
        return sku;
    }

    public String getName() {
        return name;
    }

    public BigDecimal getPrice() {
        return price;
    }

    public int getAvailableStock() {
        return availableStock;
    }

    public int getReservedStock() {
        return reservedStock;
    }

    public Long getVersion() {
        return version;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}

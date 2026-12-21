package com.ecommerce.inventory.service;

import com.ecommerce.events.InventoryReservationFailedEvent;
import com.ecommerce.events.InventoryReservedEvent;
import com.ecommerce.events.KafkaTopics;
import com.ecommerce.events.OrderCreatedEvent;
import com.ecommerce.events.OrderItemDto;
import com.ecommerce.events.PaymentFailedEvent;
import com.ecommerce.events.PaymentSucceededEvent;
import com.ecommerce.inventory.entity.InventoryReservation;
import com.ecommerce.inventory.entity.Product;
import com.ecommerce.inventory.entity.ReservationStatus;
import com.ecommerce.inventory.exception.InsufficientStockException;
import com.ecommerce.inventory.exception.ResourceNotFoundException;
import com.ecommerce.inventory.repository.InventoryReservationRepository;
import com.ecommerce.inventory.repository.ProductRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

@Service
public class InventoryReservationService {

    private static final Logger log = LoggerFactory.getLogger(InventoryReservationService.class);
    private static final int MAX_OPTIMISTIC_RETRIES = 3;
    private static final long KAFKA_ACK_TIMEOUT_SECONDS = 5L;

    private final ProductRepository productRepository;
    private final InventoryReservationRepository reservationRepository;
    private final ProductService productService;
    private final KafkaTemplate<String, Object> kafkaTemplate;
    private final TransactionTemplate transactionTemplate;

    public InventoryReservationService(
            ProductRepository productRepository,
            InventoryReservationRepository reservationRepository,
            ProductService productService,
            KafkaTemplate<String, Object> kafkaTemplate,
            TransactionTemplate transactionTemplate
    ) {
        this.productRepository = productRepository;
        this.reservationRepository = reservationRepository;
        this.productService = productService;
        this.kafkaTemplate = kafkaTemplate;
        this.transactionTemplate = transactionTemplate;
    }

    /**
     * Reserves stock for all order items using optimistic locking (@Version) retries.
     * Aggregates duplicate product IDs and locks in deterministic UUID order to prevent deadlocks.
     * Evicts Redis cache strictly after DB commit and waits for Kafka broker acknowledgment.
     */
    public void reserveStock(OrderCreatedEvent event) {
        if (event.items() == null || event.items().isEmpty()) {
            publishReservationFailure(event, "Order contains no items to reserve");
            return;
        }

        // Aggregate duplicate productId entries and sort by productId to avoid deadlocks
        Map<UUID, Integer> requestedByProduct = new TreeMap<>();
        for (OrderItemDto item : event.items()) {
            if (item.productId() == null || item.quantity() <= 0) {
                publishReservationFailure(event, "Invalid order item productId or quantity");
                return;
            }
            requestedByProduct.merge(item.productId(), item.quantity(), Math::addExact);
        }

        for (int attempt = 1; attempt <= MAX_OPTIMISTIC_RETRIES; attempt++) {
            try {
                boolean reservedNow = Boolean.TRUE.equals(
                        transactionTemplate.execute(status -> attemptReserve(event.orderId(), requestedByProduct))
                );
                if (!reservedNow) {
                    log.info("Order {} already processed in inventory; skipping duplicate event", event.orderId());
                    return;
                }

                // Evict strictly AFTER DB commit so concurrent reads never re-cache stale stock
                productService.evictProductCaches(requestedByProduct.keySet());

                InventoryReservedEvent reservedEvent = new InventoryReservedEvent(
                        event.orderId(),
                        event.orderId(),
                        event.userId(),
                        event.totalAmount(),
                        event.idempotencyKey(),
                        event.items(),
                        Instant.now()
                );
                sendEventAndAwaitAck(event.orderId().toString(), reservedEvent);
                log.info("Reserved inventory for order {} on attempt {}", event.orderId(), attempt);
                return;
            } catch (OptimisticLockingFailureException ex) {
                log.warn("Optimistic lock conflict reserving order {} (attempt {}/{})",
                        event.orderId(), attempt, MAX_OPTIMISTIC_RETRIES);
                if (attempt == MAX_OPTIMISTIC_RETRIES) {
                    publishReservationFailure(event, "High contention on product stock; please retry");
                }
            } catch (DataIntegrityViolationException ex) {
                log.info("Order {} already reserved concurrently; skipping duplicate event", event.orderId());
                return;
            } catch (ResourceNotFoundException | InsufficientStockException ex) {
                log.warn("Inventory reservation failed for order {}: {}", event.orderId(), ex.getMessage());
                publishReservationFailure(event, ex.getMessage());
                return;
            }
        }
    }

    private boolean attemptReserve(UUID orderId, Map<UUID, Integer> requestedByProduct) {
        if (reservationRepository.existsByOrderId(orderId)) {
            return false;
        }

        for (Map.Entry<UUID, Integer> entry : requestedByProduct.entrySet()) {
            UUID productId = entry.getKey();
            int quantity = entry.getValue();

            Product product = productRepository.findById(productId)
                    .orElseThrow(() -> new ResourceNotFoundException("Product not found: " + productId));

            if (product.getAvailableStock() < quantity) {
                throw new InsufficientStockException(
                        "Insufficient stock for SKU " + product.getSku()
                                + " (requested=" + quantity
                                + ", available=" + product.getAvailableStock() + ")"
                );
            }

            product.reserve(quantity);
            productRepository.saveAndFlush(product);
            reservationRepository.saveAndFlush(new InventoryReservation(orderId, product.getId(), quantity));
        }
        return true;
    }

    public void confirmReservation(PaymentSucceededEvent event) {
        finalizeReservationsWithRetry(event.orderId(), true);
    }

    public void releaseReservation(PaymentFailedEvent event) {
        finalizeReservationsWithRetry(event.orderId(), false);
    }

    /**
     * Commits confirmation/release with optimistic lock retries, then evicts Redis strictly after commit.
     */
    private void finalizeReservationsWithRetry(UUID orderId, boolean confirm) {
        for (int attempt = 1; attempt <= MAX_OPTIMISTIC_RETRIES; attempt++) {
            try {
                List<UUID> updatedProductIds = transactionTemplate.execute(
                        status -> finalizeReservationsInTx(orderId, confirm)
                );
                if (updatedProductIds == null || updatedProductIds.isEmpty()) {
                    log.info("No active RESERVED entries found for order {}; skipping", orderId);
                    return;
                }
                productService.evictProductCaches(updatedProductIds);
                log.info("{} inventory reservations for order {} on attempt {}",
                        confirm ? "Confirmed" : "Released", orderId, attempt);
                return;
            } catch (OptimisticLockingFailureException ex) {
                log.warn("Optimistic lock conflict finalizing order {} (attempt {}/{})",
                        orderId, attempt, MAX_OPTIMISTIC_RETRIES);
                if (attempt == MAX_OPTIMISTIC_RETRIES) {
                    throw ex;
                }
            }
        }
    }

    private List<UUID> finalizeReservationsInTx(UUID orderId, boolean confirm) {
        List<InventoryReservation> reservations = reservationRepository
                .findByOrderIdAndStatus(orderId, ReservationStatus.RESERVED)
                .stream()
                .sorted(Comparator.comparing(InventoryReservation::getProductId))
                .toList();

        if (reservations.isEmpty()) {
            return List.of();
        }

        for (InventoryReservation reservation : reservations) {
            Product product = productRepository.findById(reservation.getProductId())
                    .orElseThrow(() -> new ResourceNotFoundException("Product not found: " + reservation.getProductId()));
            if (confirm) {
                product.confirmReserved(reservation.getQuantity());
                reservation.markConfirmed();
            } else {
                product.releaseReserved(reservation.getQuantity());
                reservation.markReleased();
            }
            productRepository.saveAndFlush(product);
            reservationRepository.saveAndFlush(reservation);
        }
        return reservations.stream().map(InventoryReservation::getProductId).distinct().toList();
    }

    private void publishReservationFailure(OrderCreatedEvent event, String reason) {
        InventoryReservationFailedEvent failedEvent = new InventoryReservationFailedEvent(
                event.orderId(),
                event.orderId(),
                event.userId(),
                reason,
                Instant.now()
        );
        sendEventAndAwaitAck(event.orderId().toString(), failedEvent);
    }

    private void sendEventAndAwaitAck(String key, Object payload) {
        try {
            kafkaTemplate.send(KafkaTopics.INVENTORY_EVENTS, key, payload)
                    .get(KAFKA_ACK_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while publishing inventory event for order " + key, ex);
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to publish inventory event for order " + key, ex);
        }
    }
}

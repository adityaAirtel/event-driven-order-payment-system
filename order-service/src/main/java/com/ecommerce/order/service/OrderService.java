package com.ecommerce.order.service;

import com.ecommerce.events.KafkaTopics;
import com.ecommerce.events.OrderCreatedEvent;
import com.ecommerce.events.OrderItemDto;
import com.ecommerce.order.dto.CreateOrderRequest;
import com.ecommerce.order.dto.OrderItemRequest;
import com.ecommerce.order.dto.OrderResponse;
import com.ecommerce.order.entity.Order;
import com.ecommerce.order.entity.OrderItem;
import com.ecommerce.order.entity.OutboxEvent;
import com.ecommerce.order.exception.ResourceNotFoundException;
import com.ecommerce.order.repository.OrderRepository;
import com.ecommerce.order.repository.OutboxEventRepository;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.UUID;

@Service
public class OrderService {

    private static final Logger log = LoggerFactory.getLogger(OrderService.class);

    private final OrderRepository orderRepository;
    private final OutboxEventRepository outboxEventRepository;
    private final IdempotencyService idempotencyService;
    private final TransactionTemplate transactionTemplate;
    private final ObjectMapper objectMapper;

    public OrderService(
            OrderRepository orderRepository,
            OutboxEventRepository outboxEventRepository,
            IdempotencyService idempotencyService,
            TransactionTemplate transactionTemplate,
            ObjectMapper objectMapper
    ) {
        this.orderRepository = orderRepository;
        this.outboxEventRepository = outboxEventRepository;
        this.idempotencyService = idempotencyService;
        this.transactionTemplate = transactionTemplate;
        this.objectMapper = objectMapper;
    }

    public IdempotencyService.ExecutionResult createOrder(String idempotencyKey, CreateOrderRequest request) {
        validateUniqueProductIds(request);
        String trimmedKey = idempotencyKey != null ? idempotencyKey.trim() : "";
        String requestHash = hashRequest(request);
        return idempotencyService.execute(
                trimmedKey,
                requestHash,
                () -> transactionTemplate.execute(status -> persistOrderAndOutbox(trimmedKey, request))
        );
    }

    private void validateUniqueProductIds(CreateOrderRequest request) {
        Set<UUID> seen = new HashSet<>();
        for (OrderItemRequest item : request.items()) {
            if (!seen.add(item.productId())) {
                throw new IllegalArgumentException(
                        "Duplicate productId " + item.productId()
                                + " in order items; combine quantities into a single line item"
                );
            }
        }
    }

    private OrderResponse persistOrderAndOutbox(String idempotencyKey, CreateOrderRequest request) {
        // Database-level fallback if Redis evicted or restarted after TTL
        Order existing = orderRepository.findWithItemsByIdempotencyKey(idempotencyKey).orElse(null);
        if (existing != null) {
            return OrderResponse.from(existing);
        }

        BigDecimal totalAmount = request.items().stream()
                .map(item -> item.unitPrice().multiply(BigDecimal.valueOf(item.quantity())))
                .reduce(BigDecimal.ZERO, BigDecimal::add);

        Order order = new Order(request.userId(), totalAmount, idempotencyKey);
        for (OrderItemRequest itemReq : request.items()) {
            order.addItem(new OrderItem(itemReq.productId(), itemReq.quantity(), itemReq.unitPrice()));
        }

        Order savedOrder = orderRepository.saveAndFlush(order);

        List<OrderItemDto> eventItems = savedOrder.getItems().stream()
                .map(item -> new OrderItemDto(item.getProductId(), item.getQuantity(), item.getUnitPrice()))
                .toList();

        OrderCreatedEvent event = new OrderCreatedEvent(
                UUID.randomUUID(),
                savedOrder.getId(),
                savedOrder.getUserId(),
                savedOrder.getTotalAmount(),
                savedOrder.getIdempotencyKey(),
                eventItems,
                Instant.now()
        );

        OutboxEvent outbox = new OutboxEvent(
                savedOrder.getId(),
                KafkaTopics.ORDERS_CREATED,
                OrderCreatedEvent.class.getName(),
                serializeEvent(event)
        );
        outboxEventRepository.save(outbox);

        log.info("Created order {} (PENDING) with outbox event {}", savedOrder.getId(), outbox.getId());
        return OrderResponse.from(savedOrder);
    }

    @Transactional(readOnly = true)
    public OrderResponse getOrder(UUID orderId) {
        Order order = orderRepository.findWithItemsById(orderId)
                .orElseThrow(() -> new ResourceNotFoundException("Order not found: " + orderId));
        return OrderResponse.from(order);
    }

    @Transactional(readOnly = true)
    public List<OrderResponse> getOrders(UUID userId) {
        List<Order> orders = userId != null
                ? orderRepository.findWithItemsByUserIdOrderByCreatedAtDesc(userId)
                : orderRepository.findAllByOrderByCreatedAtDesc();
        return orders.stream().map(OrderResponse::from).toList();
    }

    @Transactional
    public void confirmOrder(UUID orderId) {
        Order order = orderRepository.findById(orderId)
                .orElseThrow(() -> new ResourceNotFoundException("Order not found: " + orderId));
        order.markConfirmed();
        orderRepository.save(order);
        log.info("Order {} marked CONFIRMED", orderId);
    }

    @Transactional
    public void cancelOrder(UUID orderId, String reason) {
        Order order = orderRepository.findById(orderId)
                .orElseThrow(() -> new ResourceNotFoundException("Order not found: " + orderId));
        order.markCancelled(reason);
        orderRepository.save(order);
        log.info("Order {} marked CANCELLED: {}", orderId, reason);
    }

    private String hashRequest(CreateOrderRequest request) {
        try {
            List<String> canonicalItems = request.items().stream()
                    .map(item -> item.productId() + ":" + item.quantity() + ":"
                            + item.unitPrice().stripTrailingZeros().toPlainString())
                    .sorted(Comparator.naturalOrder())
                    .toList();
            String canonical = request.userId() + "|" + String.join(",", canonicalItems);
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(canonical.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("Failed to hash order request", ex);
        }
    }

    private String serializeEvent(OrderCreatedEvent event) {
        try {
            return objectMapper.writeValueAsString(event);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to serialize OrderCreatedEvent", ex);
        }
    }
}

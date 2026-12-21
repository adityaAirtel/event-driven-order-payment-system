package com.ecommerce.order.service;

import com.ecommerce.events.KafkaTopics;
import com.ecommerce.order.dto.CreateOrderRequest;
import com.ecommerce.order.dto.OrderItemRequest;
import com.ecommerce.order.dto.OrderResponse;
import com.ecommerce.order.entity.Order;
import com.ecommerce.order.entity.OrderStatus;
import com.ecommerce.order.entity.OutboxEvent;
import com.ecommerce.order.repository.OrderRepository;
import com.ecommerce.order.repository.OutboxEventRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OrderServiceTest {

    @Mock
    private OrderRepository orderRepository;
    @Mock
    private OutboxEventRepository outboxEventRepository;
    @Mock
    private IdempotencyService idempotencyService;
    @Mock
    private TransactionTemplate transactionTemplate;

    private OrderService orderService;

    @BeforeEach
    void setUp() {
        ObjectMapper mapper = JsonMapper.builder()
                .addModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
                .build();
        orderService = new OrderService(orderRepository, outboxEventRepository, idempotencyService, transactionTemplate, mapper);
    }

    @Test
    @SuppressWarnings("unchecked")
    void createOrder_persistsOrderAndOutboxEventAtomically() {
        UUID userId = UUID.randomUUID();
        UUID productId = UUID.randomUUID();
        CreateOrderRequest request = new CreateOrderRequest(
                userId,
                List.of(new OrderItemRequest(productId, 2, new BigDecimal("150.00")))
        );

        when(orderRepository.findWithItemsByIdempotencyKey("idem-123")).thenReturn(Optional.empty());
        when(orderRepository.saveAndFlush(any(Order.class))).thenAnswer(inv -> inv.getArgument(0));
        when(transactionTemplate.execute(any())).thenAnswer(inv -> {
            TransactionCallback<OrderResponse> cb = inv.getArgument(0);
            return cb.doInTransaction(mock(TransactionStatus.class));
        });
        when(idempotencyService.execute(eq("idem-123"), anyString(), any())).thenAnswer(inv -> {
            java.util.function.Supplier<OrderResponse> supplier = inv.getArgument(2);
            return new IdempotencyService.ExecutionResult(supplier.get(), false);
        });

        IdempotencyService.ExecutionResult result = orderService.createOrder("idem-123", request);

        assertThat(result.replayed()).isFalse();
        assertThat(result.response().status()).isEqualTo(OrderStatus.PENDING);
        assertThat(result.response().totalAmount()).isEqualByComparingTo("300.00");

        ArgumentCaptor<OutboxEvent> outboxCaptor = ArgumentCaptor.forClass(OutboxEvent.class);
        verify(outboxEventRepository).save(outboxCaptor.capture());
        assertThat(outboxCaptor.getValue().getTopic()).isEqualTo(KafkaTopics.ORDERS_CREATED);
    }

    @Test
    void confirmAndCancelOrder_updatePendingStatus() {
        UUID orderId = UUID.randomUUID();
        Order order = new Order(UUID.randomUUID(), new BigDecimal("100.00"), "k1");
        when(orderRepository.findById(orderId)).thenReturn(Optional.of(order));

        orderService.confirmOrder(orderId);
        assertThat(order.getStatus()).isEqualTo(OrderStatus.CONFIRMED);

        Order pendingOrder = new Order(UUID.randomUUID(), new BigDecimal("100.00"), "k2");
        when(orderRepository.findById(orderId)).thenReturn(Optional.of(pendingOrder));

        orderService.cancelOrder(orderId, "Insufficient stock");
        assertThat(pendingOrder.getStatus()).isEqualTo(OrderStatus.CANCELLED);
        assertThat(pendingOrder.getFailureReason()).isEqualTo("Insufficient stock");
    }

    @Test
    void createOrder_rejectsDuplicateProductIds() {
        UUID userId = UUID.randomUUID();
        UUID productId = UUID.randomUUID();
        CreateOrderRequest request = new CreateOrderRequest(
                userId,
                List.of(
                        new OrderItemRequest(productId, 1, new BigDecimal("50.00")),
                        new OrderItemRequest(productId, 2, new BigDecimal("50.00"))
                )
        );

        assertThatThrownBy(() -> orderService.createOrder("dup-item-key", request))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Duplicate productId");
    }

    @Test
    void createOrder_producesSameCanonicalHashRegardlessOfOrderOrPriceScale() {
        UUID userId = UUID.randomUUID();
        UUID productA = UUID.fromString("00000000-0000-0000-0000-000000000001");
        UUID productB = UUID.fromString("00000000-0000-0000-0000-000000000002");

        CreateOrderRequest first = new CreateOrderRequest(
                userId,
                List.of(
                        new OrderItemRequest(productA, 1, new BigDecimal("100")),
                        new OrderItemRequest(productB, 2, new BigDecimal("25.5"))
                )
        );
        CreateOrderRequest second = new CreateOrderRequest(
                userId,
                List.of(
                        new OrderItemRequest(productB, 2, new BigDecimal("25.50")),
                        new OrderItemRequest(productA, 1, new BigDecimal("100.00"))
                )
        );

        ArgumentCaptor<String> hashCaptor = ArgumentCaptor.forClass(String.class);
        when(idempotencyService.execute(eq("hash-key"), hashCaptor.capture(), any()))
                .thenReturn(new IdempotencyService.ExecutionResult(null, false));

        orderService.createOrder("hash-key", first);
        orderService.createOrder("hash-key", second);

        assertThat(hashCaptor.getAllValues().get(0)).isEqualTo(hashCaptor.getAllValues().get(1));
    }
}

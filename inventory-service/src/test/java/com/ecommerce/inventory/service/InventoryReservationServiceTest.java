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
import com.ecommerce.inventory.repository.InventoryReservationRepository;
import com.ecommerce.inventory.repository.ProductRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class InventoryReservationServiceTest {

    @Mock
    private ProductRepository productRepository;
    @Mock
    private InventoryReservationRepository reservationRepository;
    @Mock
    private ProductService productService;
    @Mock
    private KafkaTemplate<String, Object> kafkaTemplate;
    @Mock
    private TransactionTemplate transactionTemplate;

    private InventoryReservationService service;

    @BeforeEach
    void setUp() {
        service = new InventoryReservationService(
                productRepository,
                reservationRepository,
                productService,
                kafkaTemplate,
                transactionTemplate
        );
        lenient().when(kafkaTemplate.send(anyString(), anyString(), any()))
                .thenReturn(CompletableFuture.completedFuture(mock(SendResult.class)));
    }

    @SuppressWarnings("unchecked")
    private void stubTransactionTemplateExecute() {
        when(transactionTemplate.execute(any())).thenAnswer(invocation -> {
            TransactionCallback<Object> callback = invocation.getArgument(0);
            return callback.doInTransaction(mock(TransactionStatus.class));
        });
    }

    @Test
    void reserveStock_reservesInventoryAndPublishesReservedEvent() {
        stubTransactionTemplateExecute();
        UUID orderId = UUID.randomUUID();
        UUID productId = UUID.randomUUID();
        Product product = new Product("SKU-1", "Phone", new BigDecimal("500.00"), 10);

        OrderCreatedEvent event = new OrderCreatedEvent(
                UUID.randomUUID(),
                orderId,
                UUID.randomUUID(),
                new BigDecimal("1000.00"),
                "idem-1",
                List.of(new OrderItemDto(productId, 2, new BigDecimal("500.00"))),
                Instant.now()
        );

        when(reservationRepository.existsByOrderId(orderId)).thenReturn(false);
        when(productRepository.findById(productId)).thenReturn(Optional.of(product));

        service.reserveStock(event);

        assertThat(product.getAvailableStock()).isEqualTo(8);
        assertThat(product.getReservedStock()).isEqualTo(2);
        verify(reservationRepository).saveAndFlush(any(InventoryReservation.class));
        verify(productService).evictProductCaches(any());

        ArgumentCaptor<Object> eventCaptor = ArgumentCaptor.forClass(Object.class);
        verify(kafkaTemplate).send(eq(KafkaTopics.INVENTORY_EVENTS), eq(orderId.toString()), eventCaptor.capture());
        assertThat(eventCaptor.getValue()).isInstanceOf(InventoryReservedEvent.class);
    }

    @Test
    void reserveStock_aggregatesDuplicateProductIdsIntoSingleReservation() {
        stubTransactionTemplateExecute();
        UUID orderId = UUID.randomUUID();
        UUID productId = UUID.randomUUID();
        Product product = new Product("SKU-DUP", "Cable", new BigDecimal("10.00"), 10);

        OrderCreatedEvent event = new OrderCreatedEvent(
                UUID.randomUUID(),
                orderId,
                UUID.randomUUID(),
                new BigDecimal("50.00"),
                "idem-dup-lines",
                List.of(
                        new OrderItemDto(productId, 2, new BigDecimal("10.00")),
                        new OrderItemDto(productId, 3, new BigDecimal("10.00"))
                ),
                Instant.now()
        );

        when(reservationRepository.existsByOrderId(orderId)).thenReturn(false);
        when(productRepository.findById(productId)).thenReturn(Optional.of(product));

        service.reserveStock(event);

        assertThat(product.getAvailableStock()).isEqualTo(5);
        assertThat(product.getReservedStock()).isEqualTo(5);
        verify(reservationRepository, times(1)).saveAndFlush(any(InventoryReservation.class));
    }

    @Test
    void reserveStock_publishesFailureWhenStockIsInsufficient() {
        stubTransactionTemplateExecute();
        UUID orderId = UUID.randomUUID();
        UUID productId = UUID.randomUUID();
        Product product = new Product("SKU-1", "Phone", new BigDecimal("500.00"), 1);

        OrderCreatedEvent event = new OrderCreatedEvent(
                UUID.randomUUID(),
                orderId,
                UUID.randomUUID(),
                new BigDecimal("1000.00"),
                "idem-2",
                List.of(new OrderItemDto(productId, 2, new BigDecimal("500.00"))),
                Instant.now()
        );

        when(reservationRepository.existsByOrderId(orderId)).thenReturn(false);
        when(productRepository.findById(productId)).thenReturn(Optional.of(product));

        service.reserveStock(event);

        assertThat(product.getAvailableStock()).isEqualTo(1);
        verify(reservationRepository, never()).saveAndFlush(any());

        ArgumentCaptor<Object> eventCaptor = ArgumentCaptor.forClass(Object.class);
        verify(kafkaTemplate).send(eq(KafkaTopics.INVENTORY_EVENTS), eq(orderId.toString()), eventCaptor.capture());
        assertThat(eventCaptor.getValue()).isInstanceOf(InventoryReservationFailedEvent.class);
    }

    @Test
    void reserveStock_retriesOnOptimisticLockConflictAndSucceeds() {
        stubTransactionTemplateExecute();
        UUID orderId = UUID.randomUUID();
        UUID productId = UUID.randomUUID();
        Product firstAttemptProduct = new Product("SKU-1", "Phone", new BigDecimal("500.00"), 5);
        Product secondAttemptProduct = new Product("SKU-1", "Phone", new BigDecimal("500.00"), 5);

        OrderCreatedEvent event = new OrderCreatedEvent(
                UUID.randomUUID(),
                orderId,
                UUID.randomUUID(),
                new BigDecimal("500.00"),
                "idem-3",
                List.of(new OrderItemDto(productId, 1, new BigDecimal("500.00"))),
                Instant.now()
        );

        when(reservationRepository.existsByOrderId(orderId)).thenReturn(false);
        when(productRepository.findById(productId))
                .thenReturn(Optional.of(firstAttemptProduct))
                .thenReturn(Optional.of(secondAttemptProduct));
        when(productRepository.saveAndFlush(firstAttemptProduct))
                .thenThrow(new OptimisticLockingFailureException("conflict"));
        when(productRepository.saveAndFlush(secondAttemptProduct))
                .thenReturn(secondAttemptProduct);

        service.reserveStock(event);

        assertThat(secondAttemptProduct.getAvailableStock()).isEqualTo(4);
        verify(productRepository, times(2)).saveAndFlush(any(Product.class));
        verify(kafkaTemplate).send(eq(KafkaTopics.INVENTORY_EVENTS), eq(orderId.toString()), any(InventoryReservedEvent.class));
    }

    @Test
    void confirmReservation_retriesOnOptimisticLockConflictAndEvictsAfterCommit() {
        stubTransactionTemplateExecute();
        UUID orderId = UUID.randomUUID();
        UUID productId = UUID.randomUUID();
        Product firstAttemptProduct = new Product("SKU-1", "Phone", new BigDecimal("500.00"), 10);
        firstAttemptProduct.reserve(2); // available=8, reserved=2
        Product secondAttemptProduct = new Product("SKU-1", "Phone", new BigDecimal("500.00"), 10);
        secondAttemptProduct.reserve(2); // fresh entity on retry after DB rollback

        InventoryReservation reservation = new InventoryReservation(orderId, productId, 2);
        PaymentSucceededEvent succeededEvent = new PaymentSucceededEvent(
                UUID.randomUUID(), orderId, UUID.randomUUID(), UUID.randomUUID(), new BigDecimal("1000.00"), Instant.now()
        );

        when(reservationRepository.findByOrderIdAndStatus(orderId, ReservationStatus.RESERVED))
                .thenReturn(List.of(reservation));
        when(productRepository.findById(productId))
                .thenReturn(Optional.of(firstAttemptProduct))
                .thenReturn(Optional.of(secondAttemptProduct));
        when(productRepository.saveAndFlush(firstAttemptProduct))
                .thenThrow(new OptimisticLockingFailureException("conflict"));
        when(productRepository.saveAndFlush(secondAttemptProduct))
                .thenReturn(secondAttemptProduct);

        service.confirmReservation(succeededEvent);

        assertThat(secondAttemptProduct.getReservedStock()).isZero();
        assertThat(reservation.getStatus()).isEqualTo(ReservationStatus.CONFIRMED);
        verify(productRepository, times(2)).saveAndFlush(any(Product.class));
        verify(productService).evictProductCaches(List.of(productId));
    }

    @Test
    void releaseReservation_returnsReservedStockToAvailableOnPaymentFailure() {
        stubTransactionTemplateExecute();
        UUID orderId = UUID.randomUUID();
        UUID productId = UUID.randomUUID();
        Product product = new Product("SKU-1", "Phone", new BigDecimal("500.00"), 10);
        product.reserve(3); // available=7, reserved=3

        InventoryReservation reservation = new InventoryReservation(orderId, productId, 3);
        PaymentFailedEvent failedEvent = new PaymentFailedEvent(
                UUID.randomUUID(),
                orderId,
                UUID.randomUUID(),
                new BigDecimal("1500.00"),
                List.of(new OrderItemDto(productId, 3, new BigDecimal("500.00"))),
                "Card declined",
                Instant.now()
        );

        when(reservationRepository.findByOrderIdAndStatus(orderId, ReservationStatus.RESERVED))
                .thenReturn(List.of(reservation));
        when(productRepository.findById(productId)).thenReturn(Optional.of(product));

        service.releaseReservation(failedEvent);

        assertThat(product.getAvailableStock()).isEqualTo(10);
        assertThat(product.getReservedStock()).isEqualTo(0);
        assertThat(reservation.getStatus()).isEqualTo(ReservationStatus.RELEASED);
        verify(productService).evictProductCaches(List.of(productId));
    }
}

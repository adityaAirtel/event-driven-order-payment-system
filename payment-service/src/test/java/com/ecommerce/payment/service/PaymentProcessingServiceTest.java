package com.ecommerce.payment.service;

import com.ecommerce.events.InventoryReservedEvent;
import com.ecommerce.events.KafkaTopics;
import com.ecommerce.events.OrderItemDto;
import com.ecommerce.events.PaymentFailedEvent;
import com.ecommerce.events.PaymentSucceededEvent;
import com.ecommerce.payment.entity.Payment;
import com.ecommerce.payment.entity.PaymentStatus;
import com.ecommerce.payment.repository.PaymentRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PaymentProcessingServiceTest {

    @Mock
    private PaymentRepository paymentRepository;
    @Mock
    private StringRedisTemplate redisTemplate;
    @Mock
    private ValueOperations<String, String> valueOperations;
    @Mock
    private KafkaTemplate<String, Object> kafkaTemplate;
    @Mock
    private TransactionTemplate transactionTemplate;

    private PaymentProcessingService service;

    @BeforeEach
    void setUp() {
        MockPaymentGateway gateway = new MockPaymentGateway(new BigDecimal("5000.00"));
        service = new PaymentProcessingService(
                paymentRepository,
                gateway,
                redisTemplate,
                kafkaTemplate,
                transactionTemplate
        );
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
    }

    @SuppressWarnings("unchecked")
    private void stubExecutionAndKafka() {
        when(transactionTemplate.execute(any())).thenAnswer(inv -> {
            TransactionCallback<Payment> cb = inv.getArgument(0);
            return cb.doInTransaction(mock(TransactionStatus.class));
        });
        when(paymentRepository.save(any(Payment.class))).thenAnswer(inv -> inv.getArgument(0));
        when(kafkaTemplate.send(anyString(), anyString(), any()))
                .thenReturn(CompletableFuture.completedFuture(mock(SendResult.class)));
    }

    private InventoryReservedEvent sampleEvent(String key, BigDecimal amount) {
        return new InventoryReservedEvent(
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                amount,
                key,
                List.of(new OrderItemDto(UUID.randomUUID(), 2, amount.divide(BigDecimal.valueOf(2)))),
                Instant.now()
        );
    }

    @Test
    void processPayment_succeedsAndPublishesSucceededEvent() {
        stubExecutionAndKafka();
        InventoryReservedEvent event = sampleEvent("pay-ok-1", new BigDecimal("2000.00"));
        when(valueOperations.setIfAbsent(eq("idempotency:payment:pay-ok-1"), eq("IN_PROGRESS"), eq(Duration.ofHours(24))))
                .thenReturn(true);
        when(paymentRepository.findByOrderId(event.orderId())).thenReturn(Optional.empty());
        when(paymentRepository.findByIdempotencyKey("pay-ok-1")).thenReturn(Optional.empty());

        service.processPayment(event);

        ArgumentCaptor<Object> captor = ArgumentCaptor.forClass(Object.class);
        verify(kafkaTemplate).send(eq(KafkaTopics.PAYMENT_EVENTS), eq(event.orderId().toString()), captor.capture());
        assertThat(captor.getValue()).isInstanceOf(PaymentSucceededEvent.class);
        verify(valueOperations).set(eq("idempotency:payment:pay-ok-1"), eq("COMPLETED"), eq(Duration.ofHours(24)));
    }

    @Test
    void processPayment_failsOverLimitAndPublishesFailedEventWithItems() {
        stubExecutionAndKafka();
        InventoryReservedEvent event = sampleEvent("pay-limit-1", new BigDecimal("6000.00"));
        when(valueOperations.setIfAbsent(eq("idempotency:payment:pay-limit-1"), eq("IN_PROGRESS"), eq(Duration.ofHours(24))))
                .thenReturn(true);
        when(paymentRepository.findByOrderId(event.orderId())).thenReturn(Optional.empty());
        when(paymentRepository.findByIdempotencyKey("pay-limit-1")).thenReturn(Optional.empty());

        service.processPayment(event);

        ArgumentCaptor<Object> captor = ArgumentCaptor.forClass(Object.class);
        verify(kafkaTemplate).send(eq(KafkaTopics.PAYMENT_EVENTS), eq(event.orderId().toString()), captor.capture());
        assertThat(captor.getValue()).isInstanceOf(PaymentFailedEvent.class);
        PaymentFailedEvent failed = (PaymentFailedEvent) captor.getValue();
        assertThat(failed.items()).hasSize(1);
    }

    @Test
    void processPayment_failsWhenKeyContainsFailKeyword() {
        stubExecutionAndKafka();
        InventoryReservedEvent event = sampleEvent("demo-fail-key", new BigDecimal("99.00"));
        when(valueOperations.setIfAbsent(eq("idempotency:payment:demo-fail-key"), eq("IN_PROGRESS"), eq(Duration.ofHours(24))))
                .thenReturn(true);
        when(paymentRepository.findByOrderId(event.orderId())).thenReturn(Optional.empty());
        when(paymentRepository.findByIdempotencyKey("demo-fail-key")).thenReturn(Optional.empty());

        service.processPayment(event);

        verify(kafkaTemplate).send(eq(KafkaTopics.PAYMENT_EVENTS), eq(event.orderId().toString()), any(PaymentFailedEvent.class));
    }

    @Test
    void processPayment_skipsDuplicateWhenRedisKeyExists() {
        InventoryReservedEvent event = sampleEvent("pay-dup-1", new BigDecimal("500.00"));
        when(valueOperations.setIfAbsent(eq("idempotency:payment:pay-dup-1"), eq("IN_PROGRESS"), eq(Duration.ofHours(24))))
                .thenReturn(false);

        service.processPayment(event);

        verify(paymentRepository, never()).save(any());
        verify(kafkaTemplate, never()).send(anyString(), anyString(), any());
    }

    @Test
    void processPayment_republishesEventWithoutRechargingWhenAlreadyInDb() {
        InventoryReservedEvent event = sampleEvent("pay-db-dup", new BigDecimal("500.00"));
        Payment existing = new Payment(
                event.orderId(), event.userId(), event.totalAmount(), event.idempotencyKey(),
                PaymentStatus.SUCCEEDED, null
        );
        when(valueOperations.setIfAbsent(eq("idempotency:payment:pay-db-dup"), eq("IN_PROGRESS"), eq(Duration.ofHours(24))))
                .thenReturn(true);
        when(paymentRepository.findByOrderId(event.orderId())).thenReturn(Optional.of(existing));
        when(kafkaTemplate.send(anyString(), anyString(), any()))
                .thenReturn(CompletableFuture.completedFuture(mock(SendResult.class)));

        service.processPayment(event);

        verify(paymentRepository, never()).save(any());
        verify(kafkaTemplate).send(eq(KafkaTopics.PAYMENT_EVENTS), eq(event.orderId().toString()), any(PaymentSucceededEvent.class));
        verify(valueOperations).set(eq("idempotency:payment:pay-db-dup"), eq("COMPLETED"), eq(Duration.ofHours(24)));
    }
}

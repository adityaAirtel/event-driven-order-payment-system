package com.ecommerce.payment.service;

import com.ecommerce.events.InventoryReservedEvent;
import com.ecommerce.events.KafkaTopics;
import com.ecommerce.events.PaymentFailedEvent;
import com.ecommerce.events.PaymentSucceededEvent;
import com.ecommerce.payment.dto.PaymentResponse;
import com.ecommerce.payment.entity.Payment;
import com.ecommerce.payment.entity.PaymentStatus;
import com.ecommerce.payment.exception.ResourceNotFoundException;
import com.ecommerce.payment.repository.PaymentRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

@Service
public class PaymentProcessingService {

    private static final Logger log = LoggerFactory.getLogger(PaymentProcessingService.class);
    private static final String KEY_PREFIX = "idempotency:payment:";
    private static final Duration KEY_TTL = Duration.ofHours(24);
    private static final String STATUS_IN_PROGRESS = "IN_PROGRESS";
    private static final String STATUS_COMPLETED = "COMPLETED";

    private final PaymentRepository paymentRepository;
    private final MockPaymentGateway paymentGateway;
    private final StringRedisTemplate redisTemplate;
    private final KafkaTemplate<String, Object> kafkaTemplate;
    private final TransactionTemplate transactionTemplate;

    public PaymentProcessingService(
            PaymentRepository paymentRepository,
            MockPaymentGateway paymentGateway,
            StringRedisTemplate redisTemplate,
            KafkaTemplate<String, Object> kafkaTemplate,
            TransactionTemplate transactionTemplate
    ) {
        this.paymentRepository = paymentRepository;
        this.paymentGateway = paymentGateway;
        this.redisTemplate = redisTemplate;
        this.kafkaTemplate = kafkaTemplate;
        this.transactionTemplate = transactionTemplate;
    }

    /**
     * Processes a payment exactly once using Redis SETNX plus DB unique constraints.
     * If a payment already exists in DB (e.g. Kafka publish timed out on a previous attempt),
     * it skips charging again and safely republishes the outcome with a deterministic eventId.
     */
    public void processPayment(InventoryReservedEvent event) {
        String redisKey = KEY_PREFIX + event.idempotencyKey();
        Boolean acquired = redisTemplate.opsForValue().setIfAbsent(redisKey, STATUS_IN_PROGRESS, KEY_TTL);
        if (!Boolean.TRUE.equals(acquired)) {
            log.info("Duplicate payment event ignored by Redis idempotency for key={}", event.idempotencyKey());
            return;
        }

        try {
            Optional<Payment> existingOpt = findExisting(event);
            Payment saved;
            if (existingOpt.isPresent()) {
                saved = existingOpt.get();
                log.info("Payment already recorded in DB for order {}; skipping duplicate charge and ensuring event is published",
                        event.orderId());
            } else {
                MockPaymentGateway.ChargeResult chargeResult =
                        paymentGateway.charge(event.totalAmount(), event.idempotencyKey());

                saved = transactionTemplate.execute(status -> {
                    PaymentStatus paymentStatus = chargeResult.success() ? PaymentStatus.SUCCEEDED : PaymentStatus.FAILED;
                    Payment payment = new Payment(
                            event.orderId(),
                            event.userId(),
                            event.totalAmount(),
                            event.idempotencyKey(),
                            paymentStatus,
                            chargeResult.failureReason()
                    );
                    return paymentRepository.save(payment);
                });

                if (saved == null) {
                    throw new IllegalStateException("Failed to persist payment for order " + event.orderId());
                }
            }

            Object outcomeEvent = buildOutcomeEvent(event, saved);
            kafkaTemplate.send(KafkaTopics.PAYMENT_EVENTS, event.orderId().toString(), outcomeEvent)
                    .get(5, TimeUnit.SECONDS);

            redisTemplate.opsForValue().set(redisKey, STATUS_COMPLETED, KEY_TTL);
            log.info("Processed payment {} for order {} with status {}",
                    saved.getId(), event.orderId(), saved.getStatus());
        } catch (Exception ex) {
            redisTemplate.delete(redisKey);
            if (ex instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            throw new IllegalStateException("Payment processing failed for order " + event.orderId(), ex);
        }
    }

    private Optional<Payment> findExisting(InventoryReservedEvent event) {
        Optional<Payment> byOrder = paymentRepository.findByOrderId(event.orderId());
        if (byOrder.isPresent()) {
            return byOrder;
        }
        return paymentRepository.findByIdempotencyKey(event.idempotencyKey());
    }

    private Object buildOutcomeEvent(InventoryReservedEvent event, Payment saved) {
        // Deterministic eventId guarantees downstream consumers deduplicate safely if republished.
        UUID deterministicEventId = saved.getId() != null ? saved.getId() : saved.getOrderId();
        if (saved.getStatus() == PaymentStatus.SUCCEEDED) {
            return new PaymentSucceededEvent(
                    deterministicEventId,
                    event.orderId(),
                    saved.getId(),
                    event.userId(),
                    saved.getAmount(),
                    Instant.now()
            );
        }
        return new PaymentFailedEvent(
                deterministicEventId,
                event.orderId(),
                event.userId(),
                saved.getAmount(),
                event.items(),
                saved.getFailureReason(),
                Instant.now()
        );
    }

    @Transactional(readOnly = true)
    public PaymentResponse getPayment(UUID paymentId) {
        Payment payment = paymentRepository.findById(paymentId)
                .orElseThrow(() -> new ResourceNotFoundException("Payment not found: " + paymentId));
        return PaymentResponse.from(payment);
    }

    @Transactional(readOnly = true)
    public PaymentResponse getPaymentByOrderId(UUID orderId) {
        Payment payment = paymentRepository.findByOrderId(orderId)
                .orElseThrow(() -> new ResourceNotFoundException("Payment not found for order: " + orderId));
        return PaymentResponse.from(payment);
    }

    @Transactional(readOnly = true)
    public List<PaymentResponse> getPayments(UUID userId) {
        List<Payment> payments = userId != null
                ? paymentRepository.findByUserIdOrderByCreatedAtDesc(userId)
                : paymentRepository.findAllByOrderByCreatedAtDesc();
        return payments.stream().map(PaymentResponse::from).toList();
    }
}

package com.ecommerce.order.service;

import com.ecommerce.order.entity.OutboxEvent;
import com.ecommerce.order.entity.OutboxStatus;
import com.ecommerce.order.repository.OutboxEventRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Polls pending outbox events and publishes them reliably to Kafka without
 * holding a database transaction open during network calls.
 */
@Component
public class OutboxPublisher {

    private static final Logger log = LoggerFactory.getLogger(OutboxPublisher.class);
    private static final long KAFKA_ACK_TIMEOUT_SECONDS = 5L;

    private final OutboxEventRepository outboxEventRepository;
    private final KafkaTemplate<String, Object> kafkaTemplate;
    private final ObjectMapper objectMapper;

    public OutboxPublisher(
            OutboxEventRepository outboxEventRepository,
            KafkaTemplate<String, Object> kafkaTemplate,
            ObjectMapper objectMapper
    ) {
        this.outboxEventRepository = outboxEventRepository;
        this.kafkaTemplate = kafkaTemplate;
        this.objectMapper = objectMapper;
    }

    @Scheduled(fixedDelay = 1000)
    public void publishPendingEvents() {
        List<OutboxEvent> pending = outboxEventRepository.findTop50ByStatusOrderByCreatedAtAsc(OutboxStatus.PENDING);
        for (OutboxEvent outbox : pending) {
            try {
                Class<?> eventClass = Class.forName(outbox.getEventType());
                Object eventPayload = objectMapper.readValue(outbox.getPayload(), eventClass);
                kafkaTemplate.send(outbox.getTopic(), outbox.getAggregateId().toString(), eventPayload)
                        .get(KAFKA_ACK_TIMEOUT_SECONDS, TimeUnit.SECONDS);
                outbox.markSent();
                outboxEventRepository.save(outbox);
                log.debug("Published outbox event {} to topic {}", outbox.getId(), outbox.getTopic());
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                log.warn("Outbox publisher interrupted while sending event {}", outbox.getId());
                return;
            } catch (Exception ex) {
                log.warn("Failed to publish outbox event {} (will retry): {}", outbox.getId(), ex.getMessage());
            }
        }
    }
}

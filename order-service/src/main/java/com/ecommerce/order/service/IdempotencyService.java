package com.ecommerce.order.service;

import com.ecommerce.order.dto.OrderResponse;
import com.ecommerce.order.exception.DuplicateRequestInProgressException;
import com.ecommerce.order.exception.IdempotencyConflictException;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.function.Supplier;

@Service
public class IdempotencyService {

    private static final String KEY_PREFIX = "idempotency:order:";
    private static final int MAX_KEY_LENGTH = 128;
    private static final Duration KEY_TTL = Duration.ofHours(24);
    private static final String STATUS_IN_PROGRESS = "IN_PROGRESS";
    private static final String STATUS_COMPLETED = "COMPLETED";

    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;

    public IdempotencyService(StringRedisTemplate redisTemplate, ObjectMapper objectMapper) {
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
    }

    public ExecutionResult execute(String idempotencyKey, String requestHash, Supplier<OrderResponse> creator) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new IllegalArgumentException("Idempotency-Key header must not be blank");
        }
        String trimmedKey = idempotencyKey.trim();
        if (trimmedKey.length() > MAX_KEY_LENGTH) {
            throw new IllegalArgumentException("Idempotency-Key must be at most " + MAX_KEY_LENGTH + " characters");
        }

        String redisKey = KEY_PREFIX + trimmedKey;
        String inProgressJson = serialize(new IdempotencyRecord(STATUS_IN_PROGRESS, requestHash, null));

        Boolean acquired = redisTemplate.opsForValue().setIfAbsent(redisKey, inProgressJson, KEY_TTL);
        if (Boolean.TRUE.equals(acquired)) {
            try {
                OrderResponse created = creator.get();
                String completedJson = serialize(new IdempotencyRecord(STATUS_COMPLETED, requestHash, created));
                redisTemplate.opsForValue().set(redisKey, completedJson, KEY_TTL);
                return new ExecutionResult(created, false);
            } catch (RuntimeException ex) {
                redisTemplate.delete(redisKey);
                throw ex;
            }
        }

        String existingJson = redisTemplate.opsForValue().get(redisKey);
        if (existingJson == null) {
            throw new DuplicateRequestInProgressException("Concurrent request detected; please retry");
        }

        IdempotencyRecord existing = deserialize(existingJson);
        if (!existing.requestHash().equals(requestHash)) {
            throw new IdempotencyConflictException(
                    "Idempotency-Key was already used with a different request payload"
            );
        }
        if (STATUS_IN_PROGRESS.equals(existing.status()) || existing.response() == null) {
            throw new DuplicateRequestInProgressException(
                    "Order request with this Idempotency-Key is currently being processed"
            );
        }

        return new ExecutionResult(existing.response(), true);
    }

    private String serialize(IdempotencyRecord record) {
        try {
            return objectMapper.writeValueAsString(record);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to serialize idempotency record", ex);
        }
    }

    private IdempotencyRecord deserialize(String json) {
        try {
            return objectMapper.readValue(json, IdempotencyRecord.class);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to deserialize idempotency record", ex);
        }
    }

    public record ExecutionResult(OrderResponse response, boolean replayed) {
    }

    record IdempotencyRecord(String status, String requestHash, OrderResponse response) {
    }
}

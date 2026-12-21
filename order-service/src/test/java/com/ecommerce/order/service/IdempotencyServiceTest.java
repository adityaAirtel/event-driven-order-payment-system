package com.ecommerce.order.service;

import com.ecommerce.order.dto.OrderResponse;
import com.ecommerce.order.entity.OrderStatus;
import com.ecommerce.order.exception.DuplicateRequestInProgressException;
import com.ecommerce.order.exception.IdempotencyConflictException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class IdempotencyServiceTest {

    @Mock
    private StringRedisTemplate redisTemplate;
    @Mock
    private ValueOperations<String, String> valueOperations;

    private ObjectMapper objectMapper;
    private IdempotencyService idempotencyService;

    @BeforeEach
    void setUp() {
        objectMapper = JsonMapper.builder()
                .addModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
                .build();
        idempotencyService = new IdempotencyService(redisTemplate, objectMapper);
        lenient().when(redisTemplate.opsForValue()).thenReturn(valueOperations);
    }

    private OrderResponse sampleResponse(String key) {
        Instant now = Instant.now();
        return new OrderResponse(
                UUID.randomUUID(),
                UUID.randomUUID(),
                OrderStatus.PENDING,
                new BigDecimal("199.00"),
                key,
                null,
                List.of(),
                now,
                now
        );
    }

    @Test
    void execute_createsAndCachesResponseWhenKeyIsNew() {
        String key = "key-new";
        OrderResponse expected = sampleResponse(key);

        when(valueOperations.setIfAbsent(eq("idempotency:order:" + key), anyString(), eq(Duration.ofHours(24))))
                .thenReturn(true);

        IdempotencyService.ExecutionResult result = idempotencyService.execute(key, "hash-1", () -> expected);

        assertThat(result.replayed()).isFalse();
        assertThat(result.response()).isEqualTo(expected);
        verify(valueOperations).set(eq("idempotency:order:" + key), anyString(), eq(Duration.ofHours(24)));
    }

    @Test
    void execute_replaysCachedResponseWithoutCallingCreator() throws Exception {
        String key = "key-dup";
        OrderResponse cached = sampleResponse(key);
        String stored = objectMapper.writeValueAsString(
                new IdempotencyService.IdempotencyRecord("COMPLETED", "hash-1", cached)
        );

        when(valueOperations.setIfAbsent(eq("idempotency:order:" + key), anyString(), eq(Duration.ofHours(24))))
                .thenReturn(false);
        when(valueOperations.get("idempotency:order:" + key)).thenReturn(stored);

        AtomicInteger calls = new AtomicInteger();
        IdempotencyService.ExecutionResult result = idempotencyService.execute(key, "hash-1", () -> {
            calls.incrementAndGet();
            return cached;
        });

        assertThat(result.replayed()).isTrue();
        assertThat(result.response()).isEqualTo(cached);
        assertThat(calls.get()).isZero();
    }

    @Test
    void execute_throwsConflictWhenPayloadHashDiffers() throws Exception {
        String key = "key-conflict";
        OrderResponse cached = sampleResponse(key);
        String stored = objectMapper.writeValueAsString(
                new IdempotencyService.IdempotencyRecord("COMPLETED", "hash-original", cached)
        );

        when(valueOperations.setIfAbsent(eq("idempotency:order:" + key), anyString(), eq(Duration.ofHours(24))))
                .thenReturn(false);
        when(valueOperations.get("idempotency:order:" + key)).thenReturn(stored);

        assertThatThrownBy(() -> idempotencyService.execute(key, "hash-different", () -> cached))
                .isInstanceOf(IdempotencyConflictException.class);
    }

    @Test
    void execute_throwsInProgressWhenRequestIsStillRunning() throws Exception {
        String key = "key-running";
        String stored = objectMapper.writeValueAsString(
                new IdempotencyService.IdempotencyRecord("IN_PROGRESS", "hash-1", null)
        );

        when(valueOperations.setIfAbsent(eq("idempotency:order:" + key), anyString(), eq(Duration.ofHours(24))))
                .thenReturn(false);
        when(valueOperations.get("idempotency:order:" + key)).thenReturn(stored);

        assertThatThrownBy(() -> idempotencyService.execute(key, "hash-1", () -> sampleResponse(key)))
                .isInstanceOf(DuplicateRequestInProgressException.class);
    }

    @Test
    void execute_deletesRedisKeyIfCreatorFails() {
        String key = "key-fail";
        when(valueOperations.setIfAbsent(eq("idempotency:order:" + key), anyString(), eq(Duration.ofHours(24))))
                .thenReturn(true);

        assertThatThrownBy(() -> idempotencyService.execute(key, "hash-1", () -> {
            throw new IllegalStateException("DB down");
        })).isInstanceOf(IllegalStateException.class);

        verify(redisTemplate).delete("idempotency:order:" + key);
    }

    @Test
    void execute_rejectsKeyLongerThan128Characters() {
        String tooLongKey = "k".repeat(129);
        assertThatThrownBy(() -> idempotencyService.execute(tooLongKey, "hash-1", () -> sampleResponse("x")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("128");
    }
}

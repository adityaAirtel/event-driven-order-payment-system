package com.ecommerce.notification.service;

import com.ecommerce.events.InventoryReservationFailedEvent;
import com.ecommerce.events.OrderItemDto;
import com.ecommerce.events.PaymentFailedEvent;
import com.ecommerce.events.PaymentSucceededEvent;
import com.ecommerce.notification.entity.NotificationLog;
import com.ecommerce.notification.entity.NotificationType;
import com.ecommerce.notification.repository.NotificationLogRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class NotificationServiceTest {

    @Mock
    private NotificationLogRepository repository;

    @InjectMocks
    private NotificationService service;

    @Test
    void sendOrderConfirmed_savesNotificationLog() {
        UUID eventId = UUID.randomUUID();
        PaymentSucceededEvent event = new PaymentSucceededEvent(
                eventId, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                new BigDecimal("198.00"), Instant.now()
        );
        when(repository.existsByEventId(eventId)).thenReturn(false);
        when(repository.saveAndFlush(any(NotificationLog.class))).thenAnswer(inv -> inv.getArgument(0));

        service.sendOrderConfirmed(event);

        ArgumentCaptor<NotificationLog> captor = ArgumentCaptor.forClass(NotificationLog.class);
        verify(repository).saveAndFlush(captor.capture());
        assertThat(captor.getValue().getType()).isEqualTo(NotificationType.ORDER_CONFIRMED);
        assertThat(captor.getValue().getMessage()).contains("198.00");
    }

    @Test
    void sendPaymentFailed_savesCancellationLog() {
        UUID eventId = UUID.randomUUID();
        PaymentFailedEvent event = new PaymentFailedEvent(
                eventId, UUID.randomUUID(), UUID.randomUUID(), new BigDecimal("5995.00"),
                List.of(new OrderItemDto(UUID.randomUUID(), 1, new BigDecimal("5995.00"))),
                "Insufficient funds", Instant.now()
        );
        when(repository.existsByEventId(eventId)).thenReturn(false);
        when(repository.saveAndFlush(any(NotificationLog.class))).thenAnswer(inv -> inv.getArgument(0));

        service.sendPaymentFailed(event);

        ArgumentCaptor<NotificationLog> captor = ArgumentCaptor.forClass(NotificationLog.class);
        verify(repository).saveAndFlush(captor.capture());
        assertThat(captor.getValue().getType()).isEqualTo(NotificationType.ORDER_CANCELLED_PAYMENT_FAILED);
        assertThat(captor.getValue().getMessage()).contains("Insufficient funds");
    }

    @Test
    void sendInventoryFailed_savesOutOfStockLog() {
        UUID eventId = UUID.randomUUID();
        InventoryReservationFailedEvent event = new InventoryReservationFailedEvent(
                eventId, UUID.randomUUID(), UUID.randomUUID(), "Out of stock", Instant.now()
        );
        when(repository.existsByEventId(eventId)).thenReturn(false);
        when(repository.saveAndFlush(any(NotificationLog.class))).thenAnswer(inv -> inv.getArgument(0));

        service.sendInventoryFailed(event);

        ArgumentCaptor<NotificationLog> captor = ArgumentCaptor.forClass(NotificationLog.class);
        verify(repository).saveAndFlush(captor.capture());
        assertThat(captor.getValue().getType()).isEqualTo(NotificationType.ORDER_CANCELLED_OUT_OF_STOCK);
    }

    @Test
    void sendPaymentFailed_truncatesMessagesLongerThan500Chars() {
        UUID eventId = UUID.randomUUID();
        String hugeReason = "X".repeat(600);
        PaymentFailedEvent event = new PaymentFailedEvent(
                eventId, UUID.randomUUID(), UUID.randomUUID(), new BigDecimal("100.00"),
                List.of(), hugeReason, Instant.now()
        );
        when(repository.existsByEventId(eventId)).thenReturn(false);
        when(repository.saveAndFlush(any(NotificationLog.class))).thenAnswer(inv -> inv.getArgument(0));

        service.sendPaymentFailed(event);

        ArgumentCaptor<NotificationLog> captor = ArgumentCaptor.forClass(NotificationLog.class);
        verify(repository).saveAndFlush(captor.capture());
        assertThat(captor.getValue().getMessage().length()).isEqualTo(500);
        assertThat(captor.getValue().getMessage()).endsWith("...");
    }

    @Test
    void duplicateEventId_isSkipped() {
        UUID eventId = UUID.randomUUID();
        PaymentSucceededEvent event = new PaymentSucceededEvent(
                eventId, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                new BigDecimal("198.00"), Instant.now()
        );
        when(repository.existsByEventId(eventId)).thenReturn(true);

        service.sendOrderConfirmed(event);

        verify(repository, never()).saveAndFlush(any());
    }
}

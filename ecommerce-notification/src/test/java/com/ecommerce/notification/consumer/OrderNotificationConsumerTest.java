package com.ecommerce.notification.consumer;

import com.ecommerce.common.constant.OrderStatus;
import com.ecommerce.common.dto.OrderInventoryMessage;
import com.ecommerce.common.dto.OrderPaidMessage;
import com.ecommerce.notification.dto.request.SendNotificationRequest;
import com.ecommerce.notification.service.NotificationService;
import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.only;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class OrderNotificationConsumerTest {

    private final NotificationService service = mock(NotificationService.class);
    private final OrderPaidConsumer paid = new OrderPaidConsumer(service);
    private final OrderCancelledConsumer cancelled = new OrderCancelledConsumer(service);

    @Test
    void listensOnOrderTopics() {
        assertEquals("order-paid", OrderPaidConsumer.class.getAnnotation(RocketMQMessageListener.class).topic());
        assertEquals("order-cancelled", OrderCancelledConsumer.class.getAnnotation(RocketMQMessageListener.class).topic());
    }

    @Test
    void sendsPaidNotificationWithPaymentTime() {
        paid.onMessage(new OrderPaidMessage("ORD1", OrderStatus.PAID, LocalDateTime.of(2026, 1, 2, 3, 4, 5)));

        assertEquals(Map.of("orderNo", "ORD1", "paidAt", "2026-01-02T03:04:05"),
                capturedRequest("ORDER_PAID").getParams());
    }

    @Test
    void sendsEmptyStringForMissingPaymentTime() {
        paid.onMessage(new OrderPaidMessage("ORD2", OrderStatus.PAID, null));

        assertEquals(Map.of("orderNo", "ORD2", "paidAt", ""), capturedRequest("ORDER_PAID").getParams());
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(ints = {OrderStatus.PENDING, OrderStatus.SHIPPED, OrderStatus.COMPLETED,
            OrderStatus.CANCELLED, OrderStatus.REFUNDED, 999})
    void skipsMessagesWithoutPaidStatus(Integer status) {
        paid.onMessage(new OrderPaidMessage("ORD3", status, LocalDateTime.of(2026, 1, 2, 3, 4, 5)));

        verifyNoInteractions(service);
    }

    @Test
    void sendsCancelledNotificationWithOnlyOrderNumber() {
        cancelled.onMessage(new OrderInventoryMessage("ORD4", List.of()));

        assertEquals(Map.of("orderNo", "ORD4"), capturedRequest("ORDER_CANCELLED").getParams());
    }

    @Test
    void propagatesPaidNotificationFailure() {
        RuntimeException failure = failSend("ORDER_PAID");
        OrderPaidMessage message = new OrderPaidMessage("ORD5", OrderStatus.PAID, null);

        assertSame(failure, assertThrows(RuntimeException.class, () -> paid.onMessage(message)));
    }

    @Test
    void propagatesCancelledNotificationFailure() {
        RuntimeException failure = failSend("ORDER_CANCELLED");
        OrderInventoryMessage message = new OrderInventoryMessage("ORD6", List.of());

        assertSame(failure, assertThrows(RuntimeException.class, () -> cancelled.onMessage(message)));
    }

    private RuntimeException failSend(String template) {
        RuntimeException failure = new IllegalStateException("Notification failed");
        when(service.send(eq(template), isNull(), any(SendNotificationRequest.class))).thenThrow(failure);
        return failure;
    }

    private SendNotificationRequest capturedRequest(String template) {
        ArgumentCaptor<SendNotificationRequest> request = ArgumentCaptor.forClass(SendNotificationRequest.class);
        verify(service, only()).send(eq(template), isNull(), request.capture());
        return request.getValue();
    }
}

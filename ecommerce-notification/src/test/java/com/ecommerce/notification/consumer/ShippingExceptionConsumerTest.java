package com.ecommerce.notification.consumer;

import com.ecommerce.common.dto.ShippingExceptionMessage;
import com.ecommerce.notification.dto.request.SendNotificationRequest;
import com.ecommerce.notification.service.NotificationService;
import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.LocalDateTime;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.only;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ShippingExceptionConsumerTest {

    private final NotificationService service = mock(NotificationService.class);
    private final ShippingExceptionConsumer consumer = new ShippingExceptionConsumer(service);

    @Test
    void listensOnShippingExceptionTopic() {
        RocketMQMessageListener listener = ShippingExceptionConsumer.class
                .getAnnotation(RocketMQMessageListener.class);
        assertNotNull(listener);
        assertEquals("shipping-exception", listener.topic());
    }

    @Test
    void sendsCompleteNotificationForStuckShipment() {
        consumer.onMessage(stuckShipment());

        assertEquals(Map.of(
                "shippingId", "1001",
                "orderNo", "ORD3003",
                "trackingNo", "TRK4004",
                "exceptionDesc", "物流超时未签收，已超过7天",
                "occurredAt", "2026-01-02T03:04:05"
        ), capturedRequest().getParams());
    }

    @Test
    void retainsMissingOptionalParametersAsEmptyStrings() {
        ShippingExceptionMessage message = stuckShipment();
        message.setTrackingNo(null);
        message.setExceptionDesc(null);
        message.setOccurredAt(null);

        consumer.onMessage(message);

        assertEquals(Map.of(
                "shippingId", "1001",
                "orderNo", "ORD3003",
                "trackingNo", "",
                "exceptionDesc", "",
                "occurredAt", ""
        ), capturedRequest().getParams());
    }

    @Test
    void propagatesNotificationServiceFailure() {
        RuntimeException failure = new IllegalStateException("Notification failed");
        when(service.send(eq("SHIPPING_EXCEPTION"), isNull(), any(SendNotificationRequest.class)))
                .thenThrow(failure);

        assertSame(failure, assertThrows(RuntimeException.class, () -> consumer.onMessage(stuckShipment())));
    }

    private SendNotificationRequest capturedRequest() {
        ArgumentCaptor<SendNotificationRequest> request = ArgumentCaptor.forClass(SendNotificationRequest.class);
        verify(service, only()).send(eq("SHIPPING_EXCEPTION"), isNull(), request.capture());
        return request.getValue();
    }

    private static ShippingExceptionMessage stuckShipment() {
        return new ShippingExceptionMessage(1001L, 2002L, "ORD3003", "TRK4004",
                "物流超时未签收，已超过7天", "stuck-check-SH9001", "shipping-exception:SH9001",
                LocalDateTime.of(2026, 1, 2, 3, 4, 5));
    }
}

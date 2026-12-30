package com.ecommerce.logistics.consumer;

import com.ecommerce.common.dto.OutboundShippedMessage;
import com.ecommerce.common.dto.ShippingDispatchedMessage;
import com.ecommerce.common.outbox.OutboxService;
import com.ecommerce.logistics.common.ShippingStatus;
import com.ecommerce.logistics.entity.ShippingOrder;
import com.ecommerce.logistics.mapper.ShippingOrderMapper;
import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.transaction.annotation.Transactional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class OutboundShippedConsumerTest {

    private final ShippingOrderMapper mapper = mock(ShippingOrderMapper.class);
    private final OutboxService outbox = mock(OutboxService.class);
    private final OutboundShippedConsumer consumer = new OutboundShippedConsumer(mapper, outbox);

    @Test
    void listensForOutboundShippedInTransaction() throws NoSuchMethodException {
        Class<OutboundShippedConsumer> type = OutboundShippedConsumer.class;
        RocketMQMessageListener listener = type.getAnnotation(RocketMQMessageListener.class);
        assertNotNull(listener);
        assertEquals("outbound-shipped", listener.topic());
        assertEquals("${spring.application.name}-consumer", listener.consumerGroup());
        assertTrue(type.getMethod("onMessage", OutboundShippedMessage.class)
                .isAnnotationPresent(Transactional.class));
    }

    @ParameterizedTest
    @CsvSource({
            "true,  tx-42, true,  tx-42",
            "false, '',    false, ''",
            ",      ,      false, outbound-shipped-42"
    })
    void updatesBeforeEnqueueAndIgnoresRedelivery(Boolean wholeOrder, String transactionId,
                                                   boolean expectedWholeOrder, String expectedTransactionId) {
        OutboundShippedMessage message = message();
        message.setTransactionId(transactionId);
        ShippingOrder pending = order(ShippingStatus.PENDING);
        pending.setWholeOrder(wholeOrder);
        when(mapper.selectById(42L)).thenReturn(pending, order(ShippingStatus.DISPATCHED));
        when(mapper.updateById(same(pending))).thenAnswer(invocation -> {
            assertEquals(ShippingStatus.DISPATCHED, pending.getShippingStatus());
            assertNotNull(pending.getShippedAt());
            return 1;
        });

        consumer.onMessage(message);
        consumer.onMessage(message);

        InOrder calls = inOrder(mapper, outbox);
        ArgumentCaptor<ShippingDispatchedMessage> payload = ArgumentCaptor.forClass(ShippingDispatchedMessage.class);
        calls.verify(mapper).selectById(42L);
        calls.verify(mapper).updateById(same(pending));
        calls.verify(outbox).enqueue(eq("shipping"), eq("S-42"), eq("shipping-dispatched"), payload.capture());
        calls.verify(mapper).selectById(42L);
        verifyNoMoreInteractions(mapper, outbox);

        ShippingDispatchedMessage event = payload.getValue();
        assertEquals(42L, event.getShippingId());
        assertEquals(81L, event.getOrderId());
        assertEquals("ORD-81", event.getOrderNo());
        assertEquals("TRACK-17", event.getTrackingNo());
        assertEquals(ShippingStatus.DISPATCHED, event.getShippingStatus());
        assertEquals(23L, event.getMerchantId());
        assertNull(event.getUserId());
        assertEquals(expectedWholeOrder, event.isWholeOrder());
        assertEquals(expectedTransactionId, event.getTransactionId());
        assertEquals("shipping-dispatched:S-42", event.getIdempotencyKey());
        assertNotNull(event.getOccurredAt());
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(longs = 0)
    void ignoresMissingShippingId(Long shippingId) {
        OutboundShippedMessage message = message();
        message.setShippingId(shippingId);

        consumer.onMessage(message);

        verifyNoInteractions(mapper, outbox);
    }

    @Test
    void failsWhenShippingRecordIsMissing() {
        assertThrows(IllegalStateException.class, () -> consumer.onMessage(message()));

        verify(mapper).selectById(42L);
        verifyNoMoreInteractions(mapper, outbox);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(ints = {ShippingStatus.DISPATCHED, ShippingStatus.IN_TRANSIT, ShippingStatus.DELIVERING,
            ShippingStatus.SIGNED, ShippingStatus.EXCEPTION, ShippingStatus.RETURNED, ShippingStatus.CANCELLED})
    void onlyReadsNonPendingOrders(Integer status) {
        when(mapper.selectById(42L)).thenReturn(order(status));

        consumer.onMessage(message());

        verify(mapper).selectById(42L);
        verifyNoMoreInteractions(mapper, outbox);
    }

    @Test
    void failsWithoutEnqueueWhenUpdateAffectsNoRows() {
        ShippingOrder pending = order(ShippingStatus.PENDING);
        when(mapper.selectById(42L)).thenReturn(pending);
        when(mapper.updateById(same(pending))).thenReturn(0);

        assertThrows(IllegalStateException.class, () -> consumer.onMessage(message()));

        verify(mapper).selectById(42L);
        verify(mapper).updateById(same(pending));
        verifyNoMoreInteractions(mapper, outbox);
    }

    @Test
    void propagatesOriginalEnqueueFailure() {
        ShippingOrder pending = order(ShippingStatus.PENDING);
        when(mapper.selectById(42L)).thenReturn(pending);
        when(mapper.updateById(same(pending))).thenReturn(1);
        RuntimeException failure = new RuntimeException("outbox unavailable");
        doThrow(failure).when(outbox).enqueue(anyString(), anyString(), anyString(), any());

        assertSame(failure, assertThrows(RuntimeException.class, () -> consumer.onMessage(message())));

        verify(mapper).selectById(42L);
        verify(mapper).updateById(same(pending));
        verify(outbox).enqueue(eq("shipping"), eq("S-42"), eq("shipping-dispatched"), isA(ShippingDispatchedMessage.class));
        verifyNoMoreInteractions(mapper, outbox);
    }

    private static OutboundShippedMessage message() {
        OutboundShippedMessage message = new OutboundShippedMessage();
        message.setShippingId(42L);
        message.setOutboundId(73L);
        message.setOrderId(99L);
        message.setOrderNo("INBOUND-99");
        return message;
    }

    private static ShippingOrder order(Integer status) {
        ShippingOrder order = new ShippingOrder();
        order.setId(42L);
        order.setShippingNo("S-42");
        order.setOrderId(81L);
        order.setOrderNo("ORD-81");
        order.setTrackingNo("TRACK-17");
        order.setMerchantId(23L);
        order.setShippingStatus(status);
        return order;
    }
}

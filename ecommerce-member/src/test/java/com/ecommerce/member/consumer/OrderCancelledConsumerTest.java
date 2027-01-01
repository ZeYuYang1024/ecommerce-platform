package com.ecommerce.member.consumer;

import com.ecommerce.common.dto.OrderInventoryMessage;
import com.ecommerce.member.checkout.CheckoutDriver;
import com.ecommerce.member.service.MemberOrderPaymentService;
import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class OrderCancelledConsumerTest {
    private static final String ORDER_NO = "member-cancelled-42";

    private final MemberOrderPaymentService payments = mock(MemberOrderPaymentService.class);
    private final OrderCancelledConsumer consumer = new OrderCancelledConsumer(payments);
    private final OrderInventoryMessage message = new OrderInventoryMessage(ORDER_NO, null);

    private CheckoutDriver installDriver() {
        CheckoutDriver driver = mock(CheckoutDriver.class);
        ReflectionTestUtils.setField(consumer, "checkout", driver);
        return driver;
    }

    @Test
    void subscribesToOrderCancelledWithApplicationGroup() {
        RocketMQMessageListener listener = OrderCancelledConsumer.class.getAnnotation(RocketMQMessageListener.class);
        assertNotNull(listener);
        assertEquals("order-cancelled", listener.topic());
        assertEquals("${spring.application.name}-order-cancelled", listener.consumerGroup());
    }

    @Test
    void cancelsOnceWithoutDriver() {
        consumer.onMessage(message);

        verify(payments).cancel(ORDER_NO);
        verifyNoMoreInteractions(payments);
    }

    @Test
    void routesBeforeCancellingWhenDriverDeclines() {
        CheckoutDriver driver = installDriver();
        // A false result exercises the listener's defensive fallback.
        when(driver.route(eq(ORDER_NO), same(message))).thenReturn(false);

        consumer.onMessage(message);

        InOrder calls = inOrder(driver, payments);
        calls.verify(driver).route(eq(ORDER_NO), same(message));
        calls.verify(payments).cancel(ORDER_NO);
        verifyNoMoreInteractions(driver, payments);
    }

    @Test
    void skipsLegacyCancellationWhenDriverTakesOver() {
        CheckoutDriver driver = installDriver();
        when(driver.route(eq(ORDER_NO), same(message))).thenReturn(true);

        consumer.onMessage(message);

        verify(driver).route(eq(ORDER_NO), same(message));
        verifyNoMoreInteractions(driver);
        verifyNoInteractions(payments);
    }

    @Test
    void routeFailurePropagatesWithoutFallback() {
        CheckoutDriver driver = installDriver();
        RuntimeException failure = new RuntimeException("route failed");
        when(driver.route(eq(ORDER_NO), same(message))).thenThrow(failure);

        assertSame(failure, assertThrows(RuntimeException.class, () -> consumer.onMessage(message)));
        verify(driver).route(eq(ORDER_NO), same(message));
        verifyNoMoreInteractions(driver);
        verifyNoInteractions(payments);
    }

    @Test
    void legacyCancellationFailurePropagatesUnchanged() {
        RuntimeException failure = new RuntimeException("cancel failed");
        doThrow(failure).when(payments).cancel(ORDER_NO);

        assertSame(failure, assertThrows(RuntimeException.class, () -> consumer.onMessage(message)));
        verify(payments).cancel(ORDER_NO);
        verifyNoMoreInteractions(payments);
    }
}

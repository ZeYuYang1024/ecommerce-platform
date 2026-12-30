package com.ecommerce.order.consumer;

import com.ecommerce.common.dto.OrderRefundedMessage;
import com.ecommerce.order.aftersale.OrderAfterSales;
import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.apache.rocketmq.spring.core.RocketMQListener;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.core.ResolvableType;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.only;
import static org.mockito.Mockito.verify;

class AfterSaleRefundedConsumerTest {
    private final OrderAfterSales.Outcomes outcomes = mock(OrderAfterSales.Outcomes.class);
    private final AfterSaleRefundedConsumer consumer = new AfterSaleRefundedConsumer(outcomes);

    @Test
    void subscribesToRefundResultsInAfterSaleGroup() {
        var listener = AfterSaleRefundedConsumer.class.getAnnotation(RocketMQMessageListener.class);
        assertNotNull(listener);
        assertEquals("order-refunded", listener.topic());
        assertEquals("${spring.application.name}-after-sale", listener.consumerGroup());
        assertEquals(OrderRefundedMessage.class, ResolvableType.forClass(AfterSaleRefundedConsumer.class)
                .as(RocketMQListener.class).getGeneric(0).getType());
    }

    @ParameterizedTest
    @MethodSource("refundResults")
    void forwardsOriginalResultOnce(OrderRefundedMessage result) {
        consumer.onMessage(result);

        verify(outcomes, only()).finish(same(result));
    }

    @ParameterizedTest
    @MethodSource("refundResults")
    void propagatesOriginalFailureWithoutRetrying(OrderRefundedMessage result) {
        var failure = new IllegalStateException("finish failed");
        doThrow(failure).when(outcomes).finish(same(result));

        var thrown = assertThrows(IllegalStateException.class, () -> consumer.onMessage(result));

        assertSame(failure, thrown);
        verify(outcomes, only()).finish(same(result));
    }

    private static Stream<OrderRefundedMessage> refundResults() {
        var occurredAt = LocalDateTime.of(2026, 4, 8, 10, 30, 15);
        return Stream.of(
                new OrderRefundedMessage("RF-1", "ORD-1", 101L, new BigDecimal("70.00"),
                        "FULL", "SUCCESS", occurredAt, "payment-refund:ORD-1:RF-1",
                        201L, null, 1, new BigDecimal("100.00"), null),
                new OrderRefundedMessage(null, "ORD-2", 102L, null,
                        "FULL", "FAILED", occurredAt, null,
                        null, "支付状态不支持此次退款", 0, null, "ORD-2:REQ-2"));
    }
}

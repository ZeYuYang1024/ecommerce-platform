package com.ecommerce.order.consumer;

import com.ecommerce.common.dto.OrderRefundedMessage;
import com.ecommerce.order.aftersale.OrderAfterSales;
import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.apache.rocketmq.spring.core.RocketMQListener;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.core.ParameterizedTypeReference;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.only;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;

class AfterSaleRefundedConsumerTest {
    private final OrderAfterSales.Outcomes outcomes = mock(OrderAfterSales.Outcomes.class);
    private final AfterSaleRefundedConsumer consumer = new AfterSaleRefundedConsumer(outcomes);

    @Test
    void subscribesToRefundResultsForAfterSales() {
        RocketMQMessageListener listener = AfterSaleRefundedConsumer.class.getAnnotation(RocketMQMessageListener.class);

        assertThat(listener).isNotNull();
        assertThat(listener.topic()).isEqualTo("order-refunded");
        assertThat(listener.consumerGroup()).isEqualTo("${spring.application.name}-after-sale");
        assertThat(AfterSaleRefundedConsumer.class.getGenericInterfaces())
                .contains(new ParameterizedTypeReference<RocketMQListener<OrderRefundedMessage>>() {}.getType());
    }

    @Test
    void forwardsManualPartialRefundOnce() {
        OrderRefundedMessage message = new OrderRefundedMessage(
                "REF-1", "ORD-1", 101L, new BigDecimal("12.30"), "PARTIAL", "SUCCESS",
                LocalDateTime.of(2026, 6, 3, 10, 15, 27), "payment-refund:ORD-1:REF-1",
                null, null, 0, new BigDecimal("32.30"), "ORD-1:manual-2");

        consumer.onMessage(message);

        verify(outcomes).finish(same(message));
        verifyNoMoreInteractions(outcomes);
    }

    @Test
    void forwardsAfterSaleFailureOnce() {
        OrderRefundedMessage message = afterSaleFailure();

        consumer.onMessage(message);

        verify(outcomes).finish(same(message));
        verifyNoMoreInteractions(outcomes);
    }

    @Test
    void propagatesFinishExceptionAndAcceptsRedelivery() {
        OrderRefundedMessage message = afterSaleFailure();
        IllegalStateException failure = new IllegalStateException("finish failed");
        doThrow(failure).doNothing().when(outcomes).finish(same(message));

        assertThat(assertThrows(IllegalStateException.class, () -> consumer.onMessage(message))).isSameAs(failure);
        verify(outcomes).finish(same(message));

        consumer.onMessage(message);

        verify(outcomes, times(2)).finish(same(message));
        verifyNoMoreInteractions(outcomes);
    }

    private static OrderRefundedMessage afterSaleFailure() {
        return new OrderRefundedMessage(
                null, "ORD-2", 102L, null, "FULL", "FAILED",
                LocalDateTime.of(2026, 6, 3, 11, 5, 31), null,
                802L, "支付状态不支持此次退款", 2, null, null);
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

        assertThat(thrown).isSameAs(failure);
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

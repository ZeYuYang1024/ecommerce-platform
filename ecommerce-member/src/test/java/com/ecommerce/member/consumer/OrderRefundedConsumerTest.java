package com.ecommerce.member.consumer;

import com.ecommerce.common.dto.OrderRefundedMessage;
import com.ecommerce.member.checkout.CheckoutDriver;
import com.ecommerce.member.dto.request.internal.RefundCompensationRequest;
import com.ecommerce.member.dto.response.internal.RefundCompensationResult;
import com.ecommerce.member.service.RefundCompensationService;
import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OrderRefundedConsumerTest {

    @Mock
    private RefundCompensationService refundCompensationService;

    @InjectMocks
    private OrderRefundedConsumer consumer;

    @Test
    void shouldMapRefundEventToCompensationRequest() {
        RefundCompensationResult result = new RefundCompensationResult();
        result.setRestoredPoints(120);
        result.setReversedGrowth(88);
        when(refundCompensationService.compensate(any())).thenReturn(result);

        OrderRefundedMessage message = new OrderRefundedMessage(
                "REF-1",
                "ORD-1",
                10001L,
                new BigDecimal("88.00"),
                "PARTIAL",
                "SUCCESS",
                LocalDateTime.of(2026, 6, 2, 13, 30),
                "payment-refund:ORD-1:REF-1");

        consumer.onMessage(message);

        ArgumentCaptor<RefundCompensationRequest> captor = ArgumentCaptor.forClass(RefundCompensationRequest.class);
        verify(refundCompensationService).compensate(captor.capture());
        RefundCompensationRequest request = captor.getValue();
        assertThat(request.getRefundNo()).isEqualTo("REF-1");
        assertThat(request.getOrderNo()).isEqualTo("ORD-1");
        assertThat(request.getUserId()).isEqualTo(10001L);
        assertThat(request.getRefundAmount()).isEqualByComparingTo("88.00");
        assertThat(request.getRefundType()).isEqualTo("PARTIAL");
        assertThat(request.getIdempotencyKey()).isEqualTo("payment-refund:ORD-1:REF-1");
        assertThat(request.getCumulativeRefundAmount()).isNull();
    }

    @Test
    void shouldListenForOrderRefundsInRefundConsumerGroup() {
        RocketMQMessageListener listener = OrderRefundedConsumer.class.getAnnotation(RocketMQMessageListener.class);
        assertThat(listener).isNotNull();
        assertThat(listener.topic()).isEqualTo("order-refunded");
        assertThat(listener.consumerGroup()).isEqualTo("${spring.application.name}-refund-consumer");
    }

    @Test
    void shouldSkipDirectCompensationWhenDriverHandlesSuccess() {
        CheckoutDriver driver = injectDriver();
        OrderRefundedMessage message = refund("SUCCESS");
        when(driver.route(eq("ORD-1"), same(message))).thenReturn(true);

        consumer.onMessage(message);

        verify(driver).route(eq("ORD-1"), same(message));
        verifyNoMoreInteractions(driver, refundCompensationService);
    }

    @Test
    void shouldCompensateOnceWithBothAmountsAfterDriverDeclinesSuccess() {
        CheckoutDriver driver = injectDriver();
        OrderRefundedMessage message = refund("SUCCESS");
        when(driver.route(eq("ORD-1"), same(message))).thenReturn(false);

        consumer.onMessage(message);

        InOrder order = inOrder(driver, refundCompensationService);
        order.verify(driver).route(eq("ORD-1"), same(message));
        ArgumentCaptor<RefundCompensationRequest> captor = ArgumentCaptor.forClass(RefundCompensationRequest.class);
        order.verify(refundCompensationService).compensate(captor.capture());
        verifyNoMoreInteractions(driver, refundCompensationService);

        RefundCompensationRequest request = captor.getValue();
        assertThat(request.getRefundNo()).isEqualTo("REF-1");
        assertThat(request.getOrderNo()).isEqualTo("ORD-1");
        assertThat(request.getUserId()).isEqualTo(10001L);
        assertThat(request.getRefundAmount()).isEqualByComparingTo("20.00");
        assertThat(request.getRefundType()).isEqualTo("PARTIAL");
        assertThat(request.getIdempotencyKey()).isEqualTo("payment-refund:ORD-1:REF-1");
        assertThat(request.getCumulativeRefundAmount()).isEqualByComparingTo("88.00");
    }

    @Test
    void shouldRouteFailedRefundWithoutCompensatingWhenDeclined() {
        CheckoutDriver driver = injectDriver();
        OrderRefundedMessage message = refund("FAILED");
        when(driver.route(eq("ORD-1"), same(message))).thenReturn(false);

        consumer.onMessage(message);

        verify(driver).route(eq("ORD-1"), same(message));
        verifyNoMoreInteractions(driver, refundCompensationService);
    }

    @Test
    void shouldPropagateRoutingFailureWithoutCompensating() {
        CheckoutDriver driver = injectDriver();
        OrderRefundedMessage message = refund("SUCCESS");
        RuntimeException failure = new IllegalStateException("routing failed");
        when(driver.route(eq("ORD-1"), same(message))).thenThrow(failure);

        assertThatThrownBy(() -> consumer.onMessage(message)).isSameAs(failure);

        verify(driver).route(eq("ORD-1"), same(message));
        verifyNoMoreInteractions(driver, refundCompensationService);
    }

    @Test
    void shouldPropagateCompensationFailureWithoutRetrying() {
        CheckoutDriver driver = injectDriver();
        OrderRefundedMessage message = refund("SUCCESS");
        RuntimeException failure = new IllegalStateException("compensation failed");
        when(driver.route(eq("ORD-1"), same(message))).thenReturn(false);
        when(refundCompensationService.compensate(any())).thenThrow(failure);

        assertThatThrownBy(() -> consumer.onMessage(message)).isSameAs(failure);

        InOrder order = inOrder(driver, refundCompensationService);
        order.verify(driver).route(eq("ORD-1"), same(message));
        order.verify(refundCompensationService).compensate(any());
        verifyNoMoreInteractions(driver, refundCompensationService);
    }

    private CheckoutDriver injectDriver() {
        CheckoutDriver driver = mock(CheckoutDriver.class);
        ReflectionTestUtils.setField(consumer, "checkout", driver);
        return driver;
    }

    private OrderRefundedMessage refund(String status) {
        OrderRefundedMessage message = new OrderRefundedMessage(
                "REF-1", "ORD-1", 10001L, new BigDecimal("20.00"), "PARTIAL", status,
                LocalDateTime.of(2026, 6, 2, 13, 30), "payment-refund:ORD-1:REF-1");
        message.setCumulativeRefundAmount(new BigDecimal("88.00"));
        return message;
    }
}

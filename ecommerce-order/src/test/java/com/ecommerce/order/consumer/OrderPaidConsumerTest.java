package com.ecommerce.order.consumer;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ecommerce.common.dto.OrderPaidMessage;
import com.ecommerce.order.entity.Order;
import com.ecommerce.order.mapper.OrderMapper;
import com.ecommerce.order.lifecycle.OrderLifecycle;
import com.ecommerce.order.lifecycle.OrderLifecycleFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OrderPaidConsumerTest {

    @Mock
    private OrderMapper orderMapper;

    @Mock
    private OrderLifecycle.PaymentWrites paymentWrites;

    private OrderPaidConsumer consumer;

    @BeforeEach
    void setUp() {
        consumer = new OrderPaidConsumer(OrderLifecycleFixture.events(orderMapper, paymentWrites));
    }

    @Test
    void shouldUpdatePendingOrderToPaid() {
        Order order = new Order();
        order.setId(1L);
        order.setOrderNo("ORD-1");
        order.setStatus(0);
        when(orderMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(order);

        OrderPaidMessage message = new OrderPaidMessage("ORD-1", 1, LocalDateTime.now());
        consumer.onMessage(message);

        verify(paymentWrites).confirmPayment(order, message);
    }

    @Test
    void shouldIgnorePaidMessageWhenOrderAlreadyShipped() {
        Order order = new Order();
        order.setId(1L);
        order.setOrderNo("ORD-1");
        order.setStatus(2);
        when(orderMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(order);

        consumer.onMessage(new OrderPaidMessage("ORD-1", 1, LocalDateTime.now()));

        verify(paymentWrites, never()).confirmPayment(any(), any());
    }

    @Test
    void shouldRouteLateSuccessfulPaymentForCancelledOrderToRefundHandling() {
        Order order = new Order();
        order.setId(1L);
        order.setStatus(4);
        when(orderMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(order);
        OrderPaidMessage message = new OrderPaidMessage("ORD-1", 1, LocalDateTime.now());

        consumer.onMessage(message);

        verify(paymentWrites).confirmPayment(order, message);
    }

    @Test
    void shouldIgnoreLegacyRefundedMessageStatus() {
        Order order = new Order();
        order.setId(1L);
        order.setOrderNo("ORD-1");
        order.setStatus(1);
        when(orderMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(order);

        consumer.onMessage(new OrderPaidMessage("ORD-1", 5, LocalDateTime.now()));

        verify(paymentWrites, never()).confirmPayment(any(), any());
    }

    @Test
    void shouldUpdatePendingOrderToCancelledWhenInventoryCompensationArrives() {
        Order order = new Order();
        order.setId(1L);
        order.setOrderNo("ORD-1");
        order.setStatus(0);
        when(orderMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(order);

        consumer.onMessage(new OrderPaidMessage("ORD-1", 4, LocalDateTime.now()));

        verify(paymentWrites).applyInventoryCompensation(any(OrderPaidMessage.class));
        verify(paymentWrites, never()).confirmPayment(any(), any());
    }
}

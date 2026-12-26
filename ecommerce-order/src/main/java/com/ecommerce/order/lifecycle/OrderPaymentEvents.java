package com.ecommerce.order.lifecycle;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ecommerce.common.constant.OrderStatus;
import com.ecommerce.common.dto.OrderInventoryMessage;
import com.ecommerce.common.dto.OrderPaidMessage;
import com.ecommerce.order.entity.Order;
import com.ecommerce.order.mapper.OrderMapper;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.stereotype.Service;

@Slf4j
@Service
@RequiredArgsConstructor
class OrderPaymentEvents implements OrderLifecycle.Events {
    private final OrderMapper orderMapper;
    private final OrderLifecycle.PaymentWrites paymentWrites;

    @Override
    public void onPaymentStatus(OrderPaidMessage message) {
        log.info("MQ received: order-paid, orderNo={}", message.getOrderNo());
        Order order =
                orderMapper.selectOne(
                        new LambdaQueryWrapper<Order>()
                                .eq(Order::getOrderNo, message.getOrderNo()));
        if (order == null) {
            log.warn("Order not found: {}", message.getOrderNo());
            return;
        }
        if (Integer.valueOf(OrderStatus.CANCELLED).equals(message.getStatus())) {
            paymentWrites.applyInventoryCompensation(message);
        } else if (Integer.valueOf(OrderStatus.PAID).equals(message.getStatus())
                && (Integer.valueOf(OrderStatus.PENDING).equals(order.getStatus())
                        || Integer.valueOf(OrderStatus.CANCELLED).equals(order.getStatus()))
                && paymentWrites.confirmPayment(order, message)) {
            log.info("Order status updated: {} -> {}", message.getOrderNo(), OrderStatus.PAID);
        }
    }

    @Override
    public void stockReserved(OrderInventoryMessage message) {
        orderMapper.markInventoryReserved(message.getOrderNo());
    }
}

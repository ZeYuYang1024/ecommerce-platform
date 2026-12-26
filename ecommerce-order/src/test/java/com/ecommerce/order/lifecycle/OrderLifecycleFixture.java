package com.ecommerce.order.lifecycle;

import com.ecommerce.common.outbox.OutboxService;
import com.ecommerce.order.lifecycle.policy.OrderPaymentWindow;
import com.ecommerce.order.mapper.OrderItemMapper;
import com.ecommerce.order.mapper.OrderMapper;

import java.time.Duration;

public final class OrderLifecycleFixture {
    private OrderLifecycleFixture() {}

    public static OrderLifecycle.Events paymentEvents(
            OrderMapper orders, OrderItemMapper items, OutboxService outbox) {
        var writes =
                new OrderLifecycleImpl(
                        orders,
                        items,
                        new OrderPaymentWindow(Duration.ofMinutes(30)),
                        null,
                        outbox);
        return new OrderPaymentEvents(orders, writes);
    }
}

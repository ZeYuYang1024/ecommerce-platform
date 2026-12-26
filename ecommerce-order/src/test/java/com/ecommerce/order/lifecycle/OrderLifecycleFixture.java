package com.ecommerce.order.lifecycle;

import com.ecommerce.common.outbox.OutboxService;
import com.ecommerce.order.lifecycle.policy.OrderPaymentWindow;
import com.ecommerce.order.mapper.OrderItemMapper;
import com.ecommerce.order.mapper.OrderMapper;
import com.ecommerce.order.query.scope.OrderMerchantScope;

public final class OrderLifecycleFixture {
    private OrderLifecycleFixture() {}

    public record WritePorts(
            OrderLifecycle lifecycle,
            OrderLifecycle.Expiry expiry,
            OrderLifecycle.PaymentWrites payment) {}

    public static WritePorts writes(
            OrderMapper orders,
            OrderItemMapper items,
            OrderPaymentWindow window,
            OrderMerchantScope scope,
            OutboxService outbox) {
        var writes = new OrderLifecycleImpl(orders, items, window, scope, outbox);
        return new WritePorts(writes, writes, writes);
    }

    public static OrderLifecycle.Events events(
            OrderMapper orders, OrderLifecycle.PaymentWrites payment) {
        return new OrderPaymentEvents(orders, payment);
    }
}

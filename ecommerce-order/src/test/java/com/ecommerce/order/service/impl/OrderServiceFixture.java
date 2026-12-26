package com.ecommerce.order.service.impl;

import com.ecommerce.common.outbox.OutboxService;
import com.ecommerce.order.checkout.OrderCheckoutFixture;
import com.ecommerce.order.client.CartClient;
import com.ecommerce.order.client.CouponClient;
import com.ecommerce.order.client.LogisticsClient;
import com.ecommerce.order.client.MemberClient;
import com.ecommerce.order.client.ProductSpuClient;
import com.ecommerce.order.internalapi.OrderInternalApiFixture;
import com.ecommerce.order.lifecycle.OrderLifecycleFixture;
import com.ecommerce.order.lifecycle.policy.OrderPaymentWindow;
import com.ecommerce.order.mapper.OrderItemMapper;
import com.ecommerce.order.mapper.OrderMapper;
import com.ecommerce.order.outbox.CouponReleaseOutboxService;
import com.ecommerce.order.query.OrderQueries;
import com.ecommerce.order.query.OrderQueriesFixture;
import com.ecommerce.order.query.scope.OrderMerchantScope;
import com.ecommerce.order.query.view.OrderViews;

import java.time.Duration;

import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.lenient;

public final class OrderServiceFixture {
    private OrderServiceFixture() {
    }

    public static OrderServiceImpl create(OrderMapper orders, OrderItemMapper items, ProductSpuClient product,
                                          CartClient cart, CouponClient coupons, MemberClient member,
                                          LogisticsClient logistics, OutboxService outbox,
                                          CouponReleaseOutboxService couponReleaseOutbox) {
        lenient().doCallRealMethod().when(items).findByOrderIds(anyList());
        lenient().doCallRealMethod().when(orders).findForReconciliation(
                nullable(java.time.LocalDateTime.class), nullable(java.time.LocalDateTime.class));

        var window = new OrderPaymentWindow(Duration.ofMinutes(30));
        var scope = new OrderMerchantScope(items, product);
        var views = new OrderViews(window);
        var queries = OrderQueriesFixture.create(orders, items, logistics, scope, views);
        var internalApi = OrderInternalApiFixture.create(orders, items, product, scope, window);
        var checkout = OrderCheckoutFixture.create(orders, items, product, cart, coupons, member, outbox,
                couponReleaseOutbox, queries, views);
        var lifecycle = OrderLifecycleFixture.writes(orders, items, window, scope, outbox);
        return new OrderServiceImpl(orders, checkout, queries, (OrderQueries.Management) queries,
                internalApi, window, outbox, lifecycle.lifecycle(), lifecycle.expiry(), lifecycle.payment());
    }
}

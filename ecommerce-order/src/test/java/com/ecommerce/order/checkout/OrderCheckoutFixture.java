package com.ecommerce.order.checkout;

import com.ecommerce.common.outbox.OutboxService;
import com.ecommerce.order.client.CartClient;
import com.ecommerce.order.client.CouponClient;
import com.ecommerce.order.client.MemberClient;
import com.ecommerce.order.client.ProductSpuClient;
import com.ecommerce.order.mapper.OrderItemMapper;
import com.ecommerce.order.mapper.OrderMapper;
import com.ecommerce.order.outbox.CouponReleaseOutboxService;
import com.ecommerce.order.query.BuyerOrderDetails;
import com.ecommerce.order.query.view.OrderViews;

import org.springframework.test.util.ReflectionTestUtils;

public final class OrderCheckoutFixture {
    private OrderCheckoutFixture() {}

    public static OrderCheckout create(
            OrderMapper orders,
            OrderItemMapper items,
            ProductSpuClient product,
            CartClient cart,
            CouponClient coupon,
            MemberClient member,
            OutboxService outbox,
            CouponReleaseOutboxService couponRelease,
            BuyerOrderDetails details,
            OrderViews views) {
        var checkout =
                new OrderCheckoutImpl(
                        orders,
                        items,
                        cart,
                        coupon,
                        product,
                        member,
                        outbox,
                        couponRelease,
                        details,
                        views);
        ReflectionTestUtils.setField(checkout, "pointsDeductionEnabled", true);
        ReflectionTestUtils.setField(checkout, "pointsPerYuan", 100);
        return checkout;
    }
}

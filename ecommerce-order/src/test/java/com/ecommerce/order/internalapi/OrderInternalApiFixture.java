package com.ecommerce.order.internalapi;

import com.ecommerce.order.client.ProductSpuClient;
import com.ecommerce.order.lifecycle.policy.OrderPaymentWindow;
import com.ecommerce.order.mapper.OrderItemMapper;
import com.ecommerce.order.mapper.OrderMapper;
import com.ecommerce.order.query.scope.OrderMerchantScope;

public final class OrderInternalApiFixture {
    private OrderInternalApiFixture() {
    }

    public static OrderInternalApi create(OrderMapper orders, OrderItemMapper items, ProductSpuClient product,
                                          OrderMerchantScope scope, OrderPaymentWindow paymentWindow) {
        return new OrderInternalApiImpl(orders, items, product, scope, paymentWindow);
    }
}

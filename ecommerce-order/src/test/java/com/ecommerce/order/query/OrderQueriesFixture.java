package com.ecommerce.order.query;

import com.ecommerce.order.client.LogisticsClient;
import com.ecommerce.order.mapper.OrderItemMapper;
import com.ecommerce.order.mapper.OrderMapper;
import com.ecommerce.order.query.scope.OrderMerchantScope;
import com.ecommerce.order.query.view.OrderViews;

public final class OrderQueriesFixture {
    private OrderQueriesFixture() {
    }

    public static OrderQueries create(OrderMapper orders, OrderItemMapper items, LogisticsClient logistics,
                                      OrderMerchantScope merchantScope, OrderViews views) {
        return new OrderQueriesImpl(orders, items, logistics, merchantScope, views);
    }
}

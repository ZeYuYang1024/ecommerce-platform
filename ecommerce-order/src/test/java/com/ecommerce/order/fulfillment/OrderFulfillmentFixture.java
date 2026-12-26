package com.ecommerce.order.fulfillment;

import com.ecommerce.order.service.OrderFulfillmentService;

public final class OrderFulfillmentFixture {
    private OrderFulfillmentFixture() {}

    public static OrderFulfillment.Events events(OrderFulfillmentService service) {
        return new OrderFulfillmentEvents(service);
    }
}

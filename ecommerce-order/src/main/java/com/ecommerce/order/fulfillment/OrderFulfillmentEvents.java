package com.ecommerce.order.fulfillment;

import com.ecommerce.order.service.OrderFulfillmentService;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
class OrderFulfillmentEvents implements OrderFulfillment.Events {
    private final OrderFulfillmentService fulfillment;

    @Override
    public void dispatched(Long orderId, boolean wholeOrder) {
        fulfillment.advance(orderId, false, wholeOrder);
    }

    @Override
    public void delivered(Long orderId, boolean wholeOrder) {
        fulfillment.advance(orderId, true, wholeOrder);
    }
}

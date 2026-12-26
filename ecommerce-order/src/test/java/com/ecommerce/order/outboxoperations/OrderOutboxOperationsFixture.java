package com.ecommerce.order.outboxoperations;

import com.ecommerce.common.outbox.OutboxService;

public final class OrderOutboxOperationsFixture {
    private OrderOutboxOperationsFixture() {}

    public static OrderOutboxOperations create(OutboxService outboxService) {
        return new OrderOutboxOperationsImpl(outboxService);
    }
}

package com.ecommerce.order.lifecycle;

import com.ecommerce.common.dto.OrderPaidMessage;
import com.ecommerce.order.entity.Order;

/** Transactional write capability for the payment event adapter after its order pre-read. */
interface OrderPaymentWrites {
    boolean confirmPayment(Order preRead, OrderPaidMessage message);

    void applyInventoryCompensation(OrderPaidMessage message);
}

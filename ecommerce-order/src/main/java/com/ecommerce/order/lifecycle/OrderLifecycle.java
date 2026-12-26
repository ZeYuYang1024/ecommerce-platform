package com.ecommerce.order.lifecycle;

import com.ecommerce.common.dto.OrderInventoryMessage;
import com.ecommerce.common.dto.OrderPaidMessage;

import java.util.List;

public interface OrderLifecycle {
    void cancelByBuyer(Long buyerId, Long orderId);

    void updateFromAdmin(Long orderId, Integer status, String userType, Long merchantId);

    void retryCompensationRefund(Long orderId);

    interface Events {
        void onPaymentStatus(OrderPaidMessage message);

        void stockReserved(OrderInventoryMessage message);
    }

    interface Expiry {
        List<Long> findDue(int limit);

        void expire(Long orderId);
    }
}

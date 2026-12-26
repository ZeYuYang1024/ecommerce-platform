package com.ecommerce.order.checkout;

import com.ecommerce.common.dto.CheckoutCartLine;
import com.ecommerce.common.dto.SeckillOrderMessage;
import com.ecommerce.common.result.Result;
import com.ecommerce.order.dto.request.CreateOrderRequest;
import com.ecommerce.order.dto.response.OrderVO;

import java.util.List;

public interface OrderCheckout {
    OrderVO place(Long buyerId, CreateOrderRequest request);

    OrderVO recover(Long buyerId, String requestId);

    Result<Void> cleanPurchasedCart(Long buyerId, String orderNo, List<CheckoutCartLine> lines);

    interface SeckillIntake {
        void accept(SeckillOrderMessage message);
    }
}

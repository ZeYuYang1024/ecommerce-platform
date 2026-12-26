package com.ecommerce.order.query;

import com.ecommerce.order.dto.response.OrderVO;

public interface BuyerOrderDetails {
    OrderVO buyerDetail(Long buyerId, Long orderId);
    OrderVO buyerDetailByNumber(Long buyerId, String orderNo);
}

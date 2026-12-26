package com.ecommerce.order.query;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ecommerce.common.result.Result;
import com.ecommerce.order.client.dto.TrackingVO;
import com.ecommerce.order.dto.response.OrderSummaryVO;
import com.ecommerce.order.dto.response.OrderVO;

import java.util.List;

public interface OrderQueries extends BuyerOrderDetails {
    Page<OrderVO> buyerOrders(Long buyerId, int page, int size, Integer status);
    List<OrderSummaryVO> buyerSummaries(Long buyerId, int limit);
    Result<TrackingVO> buyerTracking(Long buyerId, String orderNo);

    interface Management {
        Page<OrderVO> platformOrders(int page, int size, Integer status);
        Page<OrderVO> merchantOrders(Long merchantId, int page, int size, Integer status);
    }
}

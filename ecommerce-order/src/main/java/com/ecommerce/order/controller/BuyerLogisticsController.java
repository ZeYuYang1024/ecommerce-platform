package com.ecommerce.order.controller;

import com.ecommerce.common.result.Result;
import com.ecommerce.order.client.LogisticsClient;
import com.ecommerce.order.client.dto.ShippingOrderLookupVO;
import com.ecommerce.order.client.dto.TrackingVO;
import com.ecommerce.order.dto.response.OrderVO;
import com.ecommerce.order.service.OrderService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/orders/no/{orderNo}/logistics")
public class BuyerLogisticsController {
    private final OrderService orderService;
    private final LogisticsClient logisticsClient;

    public BuyerLogisticsController(OrderService orderService, LogisticsClient logisticsClient) {
        this.orderService = orderService;
        this.logisticsClient = logisticsClient;
    }

    @GetMapping
    public Result<TrackingVO> getTracking(@RequestHeader("X-User-Id") Long userId,
                                          @PathVariable String orderNo) {
        OrderVO order = orderService.getOrderByOrderNo(userId, orderNo);
        Result<ShippingOrderLookupVO> shipping = logisticsClient.getShippingByOrderId(order.getId());
        if (shipping == null || shipping.getCode() != 200 || shipping.getData() == null) {
            return Result.fail(404, "物流信息不存在");
        }
        return logisticsClient.getTrackingByShippingId(shipping.getData().getId());
    }
}

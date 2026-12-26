package com.ecommerce.order.controller;

import com.ecommerce.common.result.Result;
import com.ecommerce.order.client.dto.TrackingVO;
import com.ecommerce.order.query.OrderQueries;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/orders/no/{orderNo}/logistics")
public class BuyerLogisticsController {
    private final OrderQueries queries;

    public BuyerLogisticsController(OrderQueries queries) {
        this.queries = queries;
    }

    @GetMapping
    public Result<TrackingVO> getTracking(@RequestHeader("X-User-Id") Long userId,
                                          @PathVariable String orderNo) {
        return queries.buyerTracking(userId, orderNo);
    }
}

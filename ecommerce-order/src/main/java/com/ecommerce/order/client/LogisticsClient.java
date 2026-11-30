package com.ecommerce.order.client;

import com.ecommerce.common.result.Result;
import com.ecommerce.order.client.dto.FulfillmentSummaryVO;
import com.ecommerce.order.client.dto.ShippingOrderLookupVO;
import com.ecommerce.order.client.dto.TrackingVO;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;

import java.util.List;

@FeignClient(name = "ecommerce-logistics")
public interface LogisticsClient {

    @PostMapping("/api/v1/internal/logistics/fulfillment-summary")
    Result<List<FulfillmentSummaryVO>> getFulfillmentSummary(@RequestBody List<Long> orderIds);

    @GetMapping("/api/v1/internal/logistics/shipping/by-order/{orderId}")
    Result<ShippingOrderLookupVO> getShippingByOrderId(@PathVariable("orderId") Long orderId);

    @GetMapping("/api/v1/internal/logistics/tracking/shipping/{shippingId}")
    Result<TrackingVO> getTrackingByShippingId(@PathVariable("shippingId") Long shippingId);
}

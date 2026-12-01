package com.ecommerce.payment.client;

import com.ecommerce.common.dto.OrderInternalVO;
import com.ecommerce.common.dto.ManualRefundCommand;
import com.ecommerce.common.result.Result;
import com.ecommerce.common.dto.ReconOrderVO;
import com.ecommerce.payment.dto.request.StatusRequest;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;

import java.util.List;


@FeignClient(name = "ecommerce-order", fallbackFactory = OrderClientFallback.class)
public interface OrderClient {

    @PutMapping("/api/v1/admin/orders/{id}/status")
    Result<Void> updateStatus(@PathVariable Long id, @RequestBody StatusRequest request);

    @GetMapping("/api/v1/internal/orders/no/{orderNo}")
    Result<OrderInternalVO> getOrderByOrderNo(@PathVariable String orderNo, @RequestParam("userId") Long userId);

    @GetMapping("/api/v1/internal/orders/merchant/order-nos")
    Result<List<String>> listOrderNosByMerchant(@RequestParam("merchantId") Long merchantId);

    @GetMapping("/api/v1/internal/orders/merchant/owns-entire-order")
    Result<Boolean> merchantOwnsEntireOrder(@RequestParam("merchantId") Long merchantId,
                                            @RequestParam("orderNo") String orderNo);

    @PostMapping("/api/v1/internal/orders/{orderNo}/manual-refunds")
    Result<Void> requestManualRefund(@PathVariable String orderNo, @RequestBody ManualRefundCommand command);

    @GetMapping("/api/v1/internal/orders/{orderNo}/manual-refunds/{requestId}")
    Result<String> manualRefundState(@PathVariable String orderNo, @PathVariable String requestId);

    @PostMapping("/api/v1/internal/orders/reconciliation")
    Result<List<ReconOrderVO>> getOrdersByNumberForRecon(@RequestBody List<String> orderNumbers);

    @GetMapping("/api/v1/admin/orders/recon")
    Result<List<ReconOrderVO>> getOrdersForRecon(@RequestParam("start") String start,
                                                         @RequestParam("end") String end);
}

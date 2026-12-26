package com.ecommerce.order.controller;

import com.ecommerce.common.dto.OrderInternalVO;
import com.ecommerce.common.dto.OrderMemberVO;
import com.ecommerce.common.dto.ReconOrderVO;
import com.ecommerce.common.result.Result;
import com.ecommerce.order.internalapi.OrderInternalApi;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/v1")
public class OrderInternalController {
    private final OrderInternalApi internalApi;

    public OrderInternalController(OrderInternalApi internalApi) {
        this.internalApi = internalApi;
    }

    @GetMapping("/internal/orders/no/{orderNo}")
    public Result<OrderInternalVO> internalGetByOrderNo(@PathVariable String orderNo,
                                                        @RequestParam("userId") Long userId) {
        return internalApi.paymentSnapshot(orderNo, userId).map(Result::ok)
                .orElseGet(() -> Result.fail(404, "order not found"));
    }

    @GetMapping("/internal/orders/{id}/shipping-snapshot")
    public Result<OrderInternalVO> internalGetShippingSnapshot(@PathVariable Long id) {
        return internalApi.shippingSnapshot(id).map(Result::ok)
                .orElseGet(() -> Result.fail(404, "order not found"));
    }

    @GetMapping("/internal/orders/no/{orderNo}/member")
    public Result<OrderMemberVO> internalGetByOrderNoForMember(@PathVariable String orderNo) {
        return internalApi.memberSnapshot(orderNo).map(Result::ok)
                .orElseGet(() -> Result.fail(404, "order not found"));
    }

    @GetMapping("/internal/orders/merchant/order-nos")
    public Result<List<String>> internalListOrderNosByMerchant(@RequestParam("merchantId") Long merchantId) {
        return Result.ok(internalApi.merchantOrderNumbers(merchantId));
    }

    @GetMapping("/internal/orders/merchant/owns-entire-order")
    public Result<Boolean> merchantOwnsEntireOrder(@RequestParam Long merchantId, @RequestParam String orderNo) {
        return Result.ok(internalApi.merchantOwnsEntireOrder(merchantId, orderNo));
    }

    @PostMapping("/internal/orders/reconciliation")
    public Result<List<ReconOrderVO>> reconciliationOrders(@RequestBody List<String> numbers) {
        return internalApi.reconciliationByOrderNumbers(numbers);
    }

    @GetMapping("/internal/orders/{id}/review-eligible")
    public Result<Boolean> reviewEligible(@PathVariable Long id, @RequestParam Long userId, @RequestParam Long spuId) {
        return Result.ok(internalApi.reviewEligible(id, userId, spuId));
    }
}

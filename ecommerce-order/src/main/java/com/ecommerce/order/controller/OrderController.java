package com.ecommerce.order.controller;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ecommerce.common.result.Result;
import com.ecommerce.order.checkout.OrderCheckout;
import com.ecommerce.order.dto.request.CartCleanupRequest;
import com.ecommerce.order.dto.request.CreateOrderRequest;
import com.ecommerce.order.dto.response.OrderSummaryVO;
import com.ecommerce.order.dto.response.OrderVO;
import com.ecommerce.order.query.OrderQueries;
import com.ecommerce.order.service.OrderService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/v1")
public class OrderController {
    private final OrderCheckout checkout;
    private final OrderService orderService;
    private final OrderQueries queries;

    public OrderController(OrderCheckout checkout, OrderService orderService, OrderQueries queries) {
        this.checkout = checkout;
        this.orderService = orderService;
        this.queries = queries;
    }

    @PostMapping("/orders")
    public Result<OrderVO> create(@RequestHeader("X-User-Id") Long userId,
                                  @Valid @RequestBody CreateOrderRequest request) {
        return Result.ok(checkout.place(userId, request));
    }

    @GetMapping("/orders")
    public Result<Page<OrderVO>> listByUser(@RequestHeader("X-User-Id") Long userId,
                                            @RequestParam(defaultValue = "1") int page,
                                            @RequestParam(defaultValue = "10") int size,
                                            @RequestParam(required = false) Integer status) {
        return Result.ok(queries.buyerOrders(userId, page, size, status));
    }

    @GetMapping("/orders/summaries")
    public Result<List<OrderSummaryVO>> listSummariesByUser(@RequestHeader("X-User-Id") Long userId,
                                                            @RequestParam(defaultValue = "5") int limit) {
        return Result.ok(queries.buyerSummaries(userId, limit));
    }

    @GetMapping("/orders/no/{orderNo}")
    public Result<OrderVO> detailByOrderNo(@RequestHeader("X-User-Id") Long userId, @PathVariable String orderNo) {
        return Result.ok(queries.buyerDetailByNumber(userId, orderNo));
    }

    @GetMapping("/orders/checkout/{requestId}")
    public Result<OrderVO> detailByCheckoutRequest(@RequestHeader("X-User-Id") Long userId,
                                                   @PathVariable String requestId) {
        return Result.ok(checkout.recover(userId, requestId));
    }

    @PostMapping("/orders/no/{orderNo}/cart-cleanup")
    public Result<Void> cleanPurchasedCartItems(@RequestHeader("X-User-Id") Long userId, @PathVariable String orderNo,
                                               @Valid @RequestBody CartCleanupRequest request) {
        return checkout.cleanPurchasedCart(userId, orderNo, request.lines());
    }

    @GetMapping("/orders/{id}")
    public Result<OrderVO> detail(@RequestHeader("X-User-Id") Long userId, @PathVariable Long id) {
        return Result.ok(queries.buyerDetail(userId, id));
    }

    @PutMapping("/orders/{id}/cancel")
    public Result<Void> cancel(@RequestHeader("X-User-Id") Long userId, @PathVariable Long id) {
        orderService.cancelOrder(userId, id);
        return Result.ok();
    }
}

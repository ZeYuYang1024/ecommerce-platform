package com.ecommerce.order.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ecommerce.common.dto.OrderInternalVO;
import com.ecommerce.common.dto.OrderMemberVO;
import com.ecommerce.common.result.Result;
import com.ecommerce.order.client.ProductSpuClient;
import com.ecommerce.order.dto.request.CartCleanupRequest;
import com.ecommerce.order.dto.request.CreateOrderRequest;
import com.ecommerce.order.dto.response.OrderSummaryVO;
import com.ecommerce.order.dto.response.OrderVO;
import com.ecommerce.order.entity.Order;
import com.ecommerce.order.entity.OrderItem;
import com.ecommerce.order.mapper.OrderItemMapper;
import com.ecommerce.order.mapper.OrderMapper;
import com.ecommerce.order.service.OrderService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/api/v1")
public class OrderController {
    private final OrderMapper orderMapper;
    private final OrderItemMapper orderItemMapper;
    private final OrderService orderService;
    private final ProductSpuClient productSpuClient;

    public OrderController(OrderService orderService, OrderMapper orderMapper, OrderItemMapper orderItemMapper,
                           ProductSpuClient productSpuClient) {
        this.orderService = orderService;
        this.orderMapper = orderMapper;
        this.orderItemMapper = orderItemMapper;
        this.productSpuClient = productSpuClient;
    }

    @PostMapping("/orders")
    public Result<OrderVO> create(@RequestHeader("X-User-Id") Long userId,
                                  @Valid @RequestBody CreateOrderRequest request) {
        return Result.ok(orderService.createOrder(userId, request));
    }

    @GetMapping("/orders")
    public Result<Page<OrderVO>> listByUser(@RequestHeader("X-User-Id") Long userId,
                                            @RequestParam(defaultValue = "1") int page,
                                            @RequestParam(defaultValue = "10") int size,
                                            @RequestParam(required = false) Integer status) {
        return Result.ok(orderService.listByUser(userId, page, size, status));
    }

    @GetMapping("/orders/summaries")
    public Result<List<OrderSummaryVO>> listSummariesByUser(@RequestHeader("X-User-Id") Long userId,
                                                            @RequestParam(defaultValue = "5") int limit) {
        return Result.ok(orderService.listSummariesByUser(userId, limit));
    }

    @GetMapping("/internal/orders/no/{orderNo}")
    public Result<OrderInternalVO> internalGetByOrderNo(@PathVariable String orderNo, @RequestParam("userId") Long userId) {
        Order order = orderMapper.selectOne(
                new LambdaQueryWrapper<Order>().eq(Order::getOrderNo, orderNo).eq(Order::getUserId, userId));
        if (order == null) {
            return Result.fail(404, "order not found");
        }
        return Result.ok(toInternalVO(order, false));
    }

    @GetMapping("/internal/orders/{id}/shipping-snapshot")
    public Result<OrderInternalVO> internalGetShippingSnapshot(@PathVariable Long id) {
        Order order = orderMapper.selectById(id);
        if (order == null) {
            return Result.fail(404, "order not found");
        }
        return Result.ok(toInternalVO(order, true));
    }

    @GetMapping("/internal/orders/no/{orderNo}/member")
    public Result<OrderMemberVO> internalGetByOrderNoForMember(@PathVariable String orderNo) {
        Order order = orderMapper.selectOne(new LambdaQueryWrapper<Order>().eq(Order::getOrderNo, orderNo));
        if (order == null) {
            return Result.fail(404, "order not found");
        }
        OrderMemberVO vo = new OrderMemberVO();
        vo.setId(order.getId());
        vo.setOrderNo(order.getOrderNo());
        vo.setUserId(order.getUserId());
        vo.setTotalAmount(order.getTotalAmount());
        vo.setOriginalAmount(order.getOriginalAmount());
        vo.setPointsUsed(order.getPointsUsed());
        vo.setPointsDeductionAmount(order.getPointsDeductionAmount());
        vo.setPointsDeductionRatio(order.getPointsDeductionRatio());
        vo.setStatus(order.getStatus());
        return Result.ok(vo);
    }

    @GetMapping("/internal/orders/merchant/order-nos")
    public Result<List<String>> internalListOrderNosByMerchant(@RequestParam("merchantId") Long merchantId) {
        return Result.ok(orderService.listOrderNosByMerchant(merchantId));
    }

    @GetMapping("/internal/orders/merchant/owns-entire-order")
    public Result<Boolean> merchantOwnsEntireOrder(@RequestParam Long merchantId, @RequestParam String orderNo) {
        return Result.ok(orderService.merchantOwnsEntireOrder(merchantId, orderNo));
    }

    @PostMapping("/internal/orders/reconciliation")
    public Result<List<com.ecommerce.common.dto.ReconOrderVO>> reconciliationOrders(@RequestBody List<String> numbers) {
        if (numbers.isEmpty() || numbers.size() > 100) return Result.fail(400, "invalid order number batch");
        var orders = orderMapper.selectList(new LambdaQueryWrapper<Order>().in(Order::getOrderNo, numbers));
        return Result.ok(orders.stream().map(order -> {
            var row = new com.ecommerce.common.dto.ReconOrderVO();
            row.setOrderNo(order.getOrderNo());
            row.setAmount(order.getTotalAmount());
            row.setStatus(order.getStatus());
            row.setUpdatedAt(order.getUpdatedAt());
            return row;
        }).toList());
    }

    @GetMapping("/internal/orders/{id}/review-eligible")
    public Result<Boolean> reviewEligible(@PathVariable Long id, @RequestParam Long userId, @RequestParam Long spuId) {
        Order order = orderMapper.selectById(id);
        boolean eligible = order != null && java.util.Objects.equals(order.getUserId(), userId)
                && Integer.valueOf(com.ecommerce.common.constant.OrderStatus.COMPLETED).equals(order.getStatus())
                && orderItemMapper.exists(new LambdaQueryWrapper<OrderItem>()
                        .eq(OrderItem::getOrderId, id).eq(OrderItem::getSpuId, spuId));
        return Result.ok(eligible);
    }

    @GetMapping("/orders/no/{orderNo}")
    public Result<OrderVO> detailByOrderNo(@RequestHeader("X-User-Id") Long userId, @PathVariable String orderNo) {
        return Result.ok(orderService.getOrderByOrderNo(userId, orderNo));
    }

    @GetMapping("/orders/checkout/{requestId}")
    public Result<OrderVO> detailByCheckoutRequest(@RequestHeader("X-User-Id") Long userId,
                                                   @PathVariable String requestId) {
        return Result.ok(orderService.getOrderByCheckoutRequest(userId, requestId));
    }

    @PostMapping("/orders/no/{orderNo}/cart-cleanup")
    public Result<Void> cleanPurchasedCartItems(@RequestHeader("X-User-Id") Long userId, @PathVariable String orderNo,
                                               @Valid @RequestBody CartCleanupRequest request) {
        return orderService.cleanPurchasedCartItems(userId, orderNo, request.lines());
    }

    @GetMapping("/orders/{id}")
    public Result<OrderVO> detail(@RequestHeader("X-User-Id") Long userId, @PathVariable Long id) {
        return Result.ok(orderService.getOrder(userId, id));
    }

    @PutMapping("/orders/{id}/cancel")
    public Result<Void> cancel(@RequestHeader("X-User-Id") Long userId, @PathVariable Long id) {
        orderService.cancelOrder(userId, id);
        return Result.ok();
    }

    private OrderInternalVO toInternalVO(Order order, boolean includeItems) {
        OrderInternalVO vo = new OrderInternalVO();
        vo.setId(order.getId());
        vo.setOrderNo(order.getOrderNo());
        vo.setUserId(order.getUserId());
        vo.setTotalAmount(order.getTotalAmount());
        vo.setOriginalAmount(order.getOriginalAmount());
        vo.setPointsUsed(order.getPointsUsed());
        vo.setPointsDeductionAmount(order.getPointsDeductionAmount());
        vo.setPointsDeductionRatio(order.getPointsDeductionRatio());
        vo.setStatus(order.getStatus());
        vo.setPaymentExpiresAt(orderService.paymentExpiresAt(order));
        if (includeItems) {
            List<OrderItem> items = orderItemMapper.selectList(
                    new LambdaQueryWrapper<OrderItem>().eq(OrderItem::getOrderId, order.getId()));
            List<OrderItem> legacy = items.stream()
                    .filter(item -> !Boolean.TRUE.equals(item.getMerchantScopeRecorded())).toList();
            Map<Long, Long> merchantMap = loadMerchantMap(legacy);
            vo.setItems(items.stream().map(item -> {
                OrderInternalVO.OrderItemSnapshot snapshot = new OrderInternalVO.OrderItemSnapshot();
                snapshot.setOrderItemId(item.getId());
                snapshot.setSkuId(item.getSkuId());
                snapshot.setMerchantId(Boolean.TRUE.equals(item.getMerchantScopeRecorded())
                        ? item.getMerchantId() : merchantMap.get(item.getSkuId()));
                snapshot.setQuantity(item.getQuantity());
                return snapshot;
            }).toList());
            List<Long> owners = vo.getItems().stream().map(OrderInternalVO.OrderItemSnapshot::getMerchantId)
                    .distinct().toList();
            vo.setMerchantId(owners.size() == 1 ? owners.getFirst() : null);
        }
        return vo;
    }

    private Map<Long, Long> loadMerchantMap(List<OrderItem> items) {
        List<Long> skuIds = items.stream()
                .map(OrderItem::getSkuId)
                .filter(java.util.Objects::nonNull)
                .distinct()
                .toList();
        if (skuIds.isEmpty()) {
            return Map.of();
        }
        Result<List<com.ecommerce.common.dto.SkuBatchVO>> response = productSpuClient.batchQuerySkus(skuIds);
        if (response == null || response.getCode() != 200 || response.getData() == null) {
            return Map.of();
        }
        return response.getData().stream()
                .filter(sku -> sku != null && sku.getSkuId() != null && sku.getMerchantId() != null)
                .collect(Collectors.toMap(
                        com.ecommerce.common.dto.SkuBatchVO::getSkuId,
                        com.ecommerce.common.dto.SkuBatchVO::getMerchantId,
                        (left, right) -> left));
    }

}

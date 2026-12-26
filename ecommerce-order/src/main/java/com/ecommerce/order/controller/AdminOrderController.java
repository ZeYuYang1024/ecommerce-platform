package com.ecommerce.order.controller;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ecommerce.common.outbox.OutboxSummary;
import com.ecommerce.common.result.Result;
import com.ecommerce.common.tenant.MerchantTenantSupport;
import com.ecommerce.order.common.OrderErrorCode;
import com.ecommerce.order.dto.request.UpdateOrderStatusRequest;
import com.ecommerce.common.dto.ReconOrderVO;
import com.ecommerce.order.dto.request.OutboxRetryRequest;
import com.ecommerce.order.dto.response.OutboxMessageVO;
import com.ecommerce.order.dto.response.OrderVO;
import com.ecommerce.order.internalapi.OrderInternalApi;
import com.ecommerce.order.lifecycle.OrderLifecycle;
import com.ecommerce.order.outboxoperations.OrderOutboxOperations;
import com.ecommerce.order.query.OrderQueries;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDateTime;
import java.util.List;

@RestController
@RequestMapping("/api/v1/admin")
public class AdminOrderController {

    private final OrderOutboxOperations outboxOperations;
    private final OrderLifecycle lifecycle;

    private final OrderQueries.Management queries;
    private final OrderInternalApi internalApi;

    public AdminOrderController(OrderOutboxOperations outboxOperations, OrderLifecycle lifecycle,
                                OrderQueries.Management queries, OrderInternalApi internalApi) {
        this.outboxOperations = outboxOperations;
        this.lifecycle = lifecycle;
        this.queries = queries;
        this.internalApi = internalApi;
    }

    @GetMapping("/orders")
    public Result<Page<OrderVO>> listAll(@RequestParam(defaultValue = "1") int page,
                                          @RequestParam(defaultValue = "10") int size,
                                          @RequestParam(required = false) Integer status) {
        return Result.ok(queries.platformOrders(page, size, status));
    }

    @GetMapping("/orders/outbox")
    public Result<Page<OutboxMessageVO>> listOutbox(@RequestParam(required = false) Integer status,
                                                    @RequestParam(required = false) String topic,
                                                    @RequestParam(required = false) String aggregateId,
                                                    @RequestParam(defaultValue = "1") int page,
                                                    @RequestParam(defaultValue = "10") int size) {
        return Result.ok(outboxOperations.messages(
                new OrderOutboxOperations.Filter(topic, status, aggregateId), page, size));
    }

    @GetMapping("/orders/outbox/summary")
    public Result<OutboxSummary> getOutboxSummary(@RequestParam(required = false) Integer status,
                                                  @RequestParam(required = false) String topic,
                                                  @RequestParam(required = false) String aggregateId) {
        return Result.ok(outboxOperations.summary(new OrderOutboxOperations.Filter(topic, status, aggregateId)));
    }

    @PostMapping("/orders/outbox/retry")
    public Result<Integer> retryOutbox(@Valid @RequestBody OutboxRetryRequest request) {
        if (request.getMessageId() == null) {
            throw new IllegalArgumentException("messageId is required");
        }
        return Result.ok(outboxOperations.retryOne(request.getMessageId()));
    }

    @PostMapping("/orders/outbox/retry-batch")
    public Result<Integer> retryOutboxBatch(@Valid @RequestBody OutboxRetryRequest request) {
        if (request.getLimit() == null) {
            throw new IllegalArgumentException("limit is required");
        }
        if (request.getStatus() == null && isBlank(request.getTopic()) && isBlank(request.getAggregateId())) {
            throw new IllegalArgumentException("retry batch requires a filter");
        }
        return Result.ok(outboxOperations.retryBatch(
                new OrderOutboxOperations.Filter(request.getTopic(), request.getStatus(), request.getAggregateId()),
                request.getLimit()));
    }

    @GetMapping("/merchant/orders")
    public Result<Page<OrderVO>> listByMerchant(@RequestParam(defaultValue = "1") int page,
                                                  @RequestParam(defaultValue = "10") int size,
                                                  @RequestParam(required = false) Integer status,
                                                  @RequestHeader("X-Merchant-Id") Long merchantId) {
        return Result.ok(queries.merchantOrders(merchantId, page, size, status));
    }

    @PutMapping("/orders/{id}/status")
    public Result<Void> updateStatus(@PathVariable Long id,
                                     @Valid @RequestBody UpdateOrderStatusRequest request,
                                     @RequestHeader(value = "X-User-Type", defaultValue = "super_admin") String userType,
                                     @RequestHeader(value = "X-Merchant-Id", required = false) Long headerMerchantId) {
        lifecycle.updateFromAdmin(
                id,
                request.getStatus(),
                userType,
                MerchantTenantSupport.resolveRequestMerchantId(
                        userType, headerMerchantId, OrderErrorCode.ORDER_FORBIDDEN));
        return Result.ok();
    }

    @GetMapping("/orders/recon")
    public Result<List<ReconOrderVO>> getOrdersForRecon(@RequestParam("start") String start,
                                                         @RequestParam("end") String end) {
        LocalDateTime startTime = null, endTime = null;
        try {
            if (start != null && !start.isEmpty()) startTime = LocalDateTime.parse(start);
            if (end != null && !end.isEmpty()) endTime = LocalDateTime.parse(end);
        } catch (Exception e) {
            return Result.fail(400, "日期格式错误");
        }
        return Result.ok(internalApi.reconciliationByCreatedAt(startTime, endTime));
    }

    private boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}

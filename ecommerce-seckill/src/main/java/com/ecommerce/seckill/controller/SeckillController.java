package com.ecommerce.seckill.controller;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ecommerce.common.result.Result;
import com.ecommerce.seckill.entity.SeckillItem;
import com.ecommerce.seckill.entity.SeckillSession;
import com.ecommerce.seckill.dto.request.SeckillOrderRequest;
import com.ecommerce.seckill.service.SeckillService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
@RequiredArgsConstructor
public class SeckillController {

    private final SeckillService seckillService;

    @GetMapping("/seckill/sessions")
    public Result<Page<SeckillSession>> activeSessions(
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "10") int size,
            @RequestParam(defaultValue = "false") boolean activeOnly) {
        return Result.ok(activeOnly ? seckillService.activeSessions(page, size) : seckillService.listSessions(page, size));
    }

    @GetMapping("/seckill/sessions/{sessionId}/items/{itemId}")
    public Result<ItemDetail> itemDetail(@PathVariable Long sessionId, @PathVariable Long itemId) {
        return Result.ok(new ItemDetail(seckillService.getSession(sessionId), seckillService.getItem(sessionId, itemId)));
    }

    public record ItemDetail(SeckillSession session, SeckillItem item) {}

    @GetMapping("/seckill/items")
    public Result<Page<SeckillItem>> items(
            @RequestParam Long sessionId,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "10") int size) {
        return Result.ok(seckillService.listItems(sessionId, page, size));
    }

    @PostMapping("/seckill/order")
    public Result<String> placeOrder(@RequestHeader("X-User-Id") Long userId,
                                     @Valid @RequestBody SeckillOrderRequest request) {
        return Result.ok(seckillService.placeOrder(request.getItemId(), userId,
                request.getClientRequestId(), request.getReceiverName(), request.getReceiverPhone(),
                request.getReceiverAddress()));
    }

    @GetMapping("/seckill/order-requests/{requestId}")
    public Result<SeckillService.OrderRequestStatus> orderRequest(
            @RequestHeader("X-User-Id") Long userId,
            @PathVariable @Pattern(regexp = "[a-z0-9_-]{1,48}") String requestId,
            @RequestParam @Positive Long itemId) {
        return Result.ok(seckillService.findOrderRequest(userId, requestId, itemId));
    }
}

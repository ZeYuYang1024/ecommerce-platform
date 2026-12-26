package com.ecommerce.order.service.impl;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ecommerce.common.dto.CheckoutCartLine;
import com.ecommerce.common.dto.OrderPaidMessage;
import com.ecommerce.common.outbox.OutboxMessage;
import com.ecommerce.common.outbox.OutboxQuery;
import com.ecommerce.common.outbox.OutboxService;
import com.ecommerce.common.outbox.OutboxSummary;
import com.ecommerce.common.result.Result;
import com.ecommerce.order.checkout.OrderCheckout;
import com.ecommerce.order.dto.request.CreateOrderRequest;
import com.ecommerce.order.dto.response.OrderSummaryVO;
import com.ecommerce.order.dto.response.OrderVO;
import com.ecommerce.order.dto.response.OutboxMessageVO;
import com.ecommerce.order.entity.Order;
import com.ecommerce.order.mapper.OrderMapper;
import com.ecommerce.order.internalapi.OrderInternalApi;
import com.ecommerce.order.lifecycle.OrderLifecycle;
import com.ecommerce.order.lifecycle.policy.OrderPaymentWindow;
import com.ecommerce.order.query.OrderQueries;
import com.ecommerce.order.service.OrderService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;

@Service
@RequiredArgsConstructor
public class OrderServiceImpl implements OrderService {

    private final OrderMapper orderMapper;
    private final OrderCheckout checkout;
    private final OrderQueries queries;
    private final OrderQueries.Management managementQueries;
    private final OrderInternalApi internalApi;
    private final OrderPaymentWindow paymentWindow;
    private final OutboxService outboxService;
    private final OrderLifecycle lifecycle;
    private final OrderLifecycle.Expiry expiry;
    private final OrderLifecycle.PaymentWrites paymentWrites;

    @Override
    public OrderVO createOrder(Long userId, CreateOrderRequest request) {
        return checkout.place(userId, request);
    }

    @Override
    public OrderVO getOrderByCheckoutRequest(Long userId, String requestId) {
        return checkout.recover(userId, requestId);
    }

    @Override
    public Result<Void> cleanPurchasedCartItems(Long userId, String orderNo, List<CheckoutCartLine> lines) {
        return checkout.cleanPurchasedCart(userId, orderNo, lines);
    }

    @Override
    public OrderVO getOrderByOrderNo(Long userId, String orderNo) {
        return queries.buyerDetailByNumber(userId, orderNo);
    }

    @Override
    public OrderVO getOrder(Long userId, Long id) {
        return queries.buyerDetail(userId, id);
    }

    @Override
    public Page<OrderVO> listByUser(Long userId, int page, int size) {
        return listByUser(userId, page, size, null);
    }

    @Override
    public Page<OrderVO> listByUser(Long userId, int page, int size, Integer status) {
        return queries.buyerOrders(userId, page, size, status);
    }

    @Override
    public List<OrderSummaryVO> listSummariesByUser(Long userId, int limit) {
        return queries.buyerSummaries(userId, limit);
    }

    @Override
    public void cancelOrder(Long userId, Long id) {
        lifecycle.cancelByBuyer(userId, id);
    }

    @Override
    public LocalDateTime paymentExpiresAt(Order order) {
        return paymentWindow.expiresAt(order.getCreatedAt());
    }

    @Override
    public List<Long> expiredPendingOrders(int limit) {
        return expiry.findDue(limit);
    }

    @Override
    public void expirePendingOrder(Long id) {
        expiry.expire(id);
    }

    @Override
    public Page<OrderVO> listAll(int page, int size, Integer status) {
        return managementQueries.platformOrders(page, size, status);
    }

    @Override
    public Page<OrderVO> listByMerchant(Long merchantId, int page, int size, Integer status) {
        return managementQueries.merchantOrders(merchantId, page, size, status);
    }

    @Override
    public List<String> listOrderNosByMerchant(Long merchantId) {
        return internalApi.merchantOrderNumbers(merchantId);
    }

    @Override
    public boolean merchantOwnsEntireOrder(Long merchantId, String orderNo) {
        return internalApi.merchantOwnsEntireOrder(merchantId, orderNo);
    }

    @Override
    public List<Order> listForRecon(LocalDateTime start, LocalDateTime end) {
        return orderMapper.findForReconciliation(start, end);
    }

    @Override
    public void updateStatus(Long id, Integer status, String userType, Long merchantId) {
        lifecycle.updateFromAdmin(id, status, userType, merchantId);
    }

    @Override
    public boolean confirmPayment(Order order, OrderPaidMessage message) {
        return paymentWrites.confirmPayment(order, message);
    }

    @Override
    public void applyInventoryCompensation(OrderPaidMessage message) {
        paymentWrites.applyInventoryCompensation(message);
    }

    @Override
    public void retryCompensationRefund(Long id) {
        lifecycle.retryCompensationRefund(id);
    }

    @Override
    public Page<OutboxMessageVO> listOutbox(OutboxQuery query, int page, int size) {
        Page<OutboxMessage> result = outboxService.queryMessages(query, page, size);
        Page<OutboxMessageVO> voPage = new Page<>(result.getCurrent(), result.getSize(), result.getTotal());
        voPage.setRecords(result.getRecords().stream().map(this::toOutboxVO).toList());
        return voPage;
    }

    @Override
    public OutboxSummary getOutboxSummary(OutboxQuery query) {
        return outboxService.summarize(query);
    }

    @Override
    public int retryOutboxMessage(Long messageId) {
        return outboxService.retryMessage(messageId) ? 1 : 0;
    }

    @Override
    public int retryOutboxBatch(OutboxQuery query, int limit) {
        return outboxService.retryBatch(query, limit);
    }

    private OutboxMessageVO toOutboxVO(OutboxMessage message) {
        OutboxMessageVO vo = new OutboxMessageVO();
        vo.setId(message.getId());
        vo.setAggregateId(message.getAggregateId());
        vo.setTopic(message.getTopic());
        vo.setStatus(message.getStatus());
        vo.setRetryCount(message.getRetryCount());
        vo.setNextRetryAt(message.getNextRetryAt());
        vo.setLastError(message.getLastError());
        vo.setCreatedAt(message.getCreatedAt());
        return vo;
    }
}

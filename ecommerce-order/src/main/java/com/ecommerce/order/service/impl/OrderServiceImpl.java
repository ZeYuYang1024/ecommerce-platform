package com.ecommerce.order.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ecommerce.common.constant.OrderStatus;
import com.ecommerce.common.dto.CheckoutCartLine;
import com.ecommerce.common.dto.CompensationRefundRequest;
import com.ecommerce.common.dto.CouponReleaseMessage;
import com.ecommerce.common.dto.OrderInventoryMessage;
import com.ecommerce.common.dto.OrderItemMessage;
import com.ecommerce.common.dto.OrderPaidMessage;
import com.ecommerce.common.dto.RecommendationSignal;
import com.ecommerce.common.dto.SeckillStockReleaseMessage;
import com.ecommerce.common.outbox.OutboxMessage;
import com.ecommerce.common.outbox.OutboxQuery;
import com.ecommerce.common.outbox.OutboxService;
import com.ecommerce.common.outbox.OutboxSummary;
import com.ecommerce.common.result.BusinessException;
import com.ecommerce.common.result.Result;
import com.ecommerce.order.checkout.OrderCheckout;
import com.ecommerce.order.common.OrderErrorCode;
import com.ecommerce.order.dto.request.CreateOrderRequest;
import com.ecommerce.order.dto.response.OrderSummaryVO;
import com.ecommerce.order.dto.response.OrderVO;
import com.ecommerce.order.dto.response.OutboxMessageVO;
import com.ecommerce.order.entity.Order;
import com.ecommerce.order.entity.OrderItem;
import com.ecommerce.order.mapper.OrderItemMapper;
import com.ecommerce.order.mapper.OrderMapper;
import com.ecommerce.order.internalapi.OrderInternalApi;
import com.ecommerce.order.lifecycle.policy.OrderPaymentWindow;
import com.ecommerce.order.query.OrderQueries;
import com.ecommerce.order.query.scope.OrderMerchantScope;
import com.ecommerce.order.service.OrderService;
import com.ecommerce.order.transaction.OrderTransactionCoordinator;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Objects;

@Service
public class OrderServiceImpl implements OrderService {

    private final OrderMapper orderMapper;
    private final OrderItemMapper itemMapper;
    private final OrderCheckout checkout;
    private final OrderQueries queries;
    private final OrderQueries.Management managementQueries;
    private final OrderInternalApi internalApi;
    private final OrderPaymentWindow paymentWindow;
    private final OrderMerchantScope merchantScope;
    private final OutboxService outboxService;

    public OrderServiceImpl(OrderMapper orderMapper, OrderItemMapper itemMapper, OrderCheckout checkout,
                            OrderQueries queries, OrderQueries.Management managementQueries, OrderInternalApi internalApi,
                            OrderPaymentWindow paymentWindow, OrderMerchantScope merchantScope, OutboxService outboxService) {
        this.orderMapper = orderMapper;
        this.itemMapper = itemMapper;
        this.checkout = checkout;
        this.queries = queries;
        this.managementQueries = managementQueries;
        this.internalApi = internalApi;
        this.paymentWindow = paymentWindow;
        this.merchantScope = merchantScope;
        this.outboxService = outboxService;
    }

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
    @Transactional
    public void cancelOrder(Long userId, Long id) {
        Order order = orderMapper.selectById(id);
        if (order == null) {
            throw new BusinessException(OrderErrorCode.ORDER_NOT_FOUND);
        }
        if (!Objects.equals(order.getUserId(), userId)) {
            throw new BusinessException(OrderErrorCode.ORDER_FORBIDDEN);
        }
        if (!Objects.equals(order.getStatus(), OrderStatus.PENDING)
                || !orderMapper.transitionStatus(id, OrderStatus.PENDING, OrderStatus.CANCELLED)) {
            throw new BusinessException(OrderErrorCode.ORDER_NOT_PENDING);
        }

        publishCancellation(order);
    }

    @Override
    public LocalDateTime paymentExpiresAt(Order order) {
        return paymentWindow.expiresAt(order.getCreatedAt());
    }

    @Override
    public List<Long> expiredPendingOrders(int limit) {
        return orderMapper.findExpiredPending(paymentWindow.expiryCutoff(LocalDateTime.now()), limit);
    }

    @Override
    @Transactional
    public void expirePendingOrder(Long id) {
        Order order = orderMapper.selectById(id);
        if (order == null || !Integer.valueOf(OrderStatus.PENDING).equals(order.getStatus())
                || !paymentHasExpired(order, LocalDateTime.now())) return;
        if (orderMapper.transitionStatus(id, OrderStatus.PENDING, OrderStatus.CANCELLED)) {
            publishCancellation(order);
        }
    }

    private boolean paymentHasExpired(Order order, LocalDateTime time) {
        return paymentWindow.hasExpired(order.getCreatedAt(), time);
    }

    private void publishCancellation(Order order) {
        List<OrderItemMessage> releaseItems = itemMapper.selectList(new LambdaQueryWrapper<OrderItem>()
                        .eq(OrderItem::getOrderId, order.getId())).stream()
                .map(item -> new OrderItemMessage(item.getSkuId(), item.getQuantity())).toList();
        outboxService.enqueue("order", order.getOrderNo(), "order-cancelled",
                new OrderInventoryMessage(order.getOrderNo(), releaseItems));
        if (order.getSeckillItemId() != null) {
            outboxService.enqueue("order", order.getOrderNo(), SeckillStockReleaseMessage.TOPIC,
                    new SeckillStockReleaseMessage(order.getSeckillItemId(), order.getOrderNo()));
        }
        if (order.getUserCouponId() != null) {
            outboxService.enqueue("order", order.getOrderNo(), CouponReleaseMessage.TOPIC,
                    new CouponReleaseMessage(order.getUserCouponId(), order.getOrderNo()));
        }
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
    @Transactional
    public void updateStatus(Long id, Integer status, String userType, Long merchantId) {
        Order order = orderMapper.selectById(id);
        if (order == null) {
            throw new BusinessException(OrderErrorCode.ORDER_NOT_FOUND);
        }
        ensureMerchantOwnsOrder(order, userType, merchantId);
        Integer currentStatus = order.getStatus();
        validateStatusTransition(currentStatus, status);
        if (Objects.equals(currentStatus, status)) {
            return;
        }
        if (!orderMapper.transitionStatus(id, currentStatus, status)) {
            throw new BusinessException(OrderErrorCode.ORDER_NOT_PENDING);
        }
        publishCancellation(order);
    }

    @Override
    @Transactional
    public boolean confirmPayment(Order order, OrderPaidMessage message) {
        Order locked = lockOrderByNumber(message.getOrderNo());
        if (locked == null) return false;
        if (Integer.valueOf(OrderStatus.CANCELLED).equals(locked.getStatus())) {
            requestCompensationRefund(locked, "订单在支付确认前已取消");
            return false;
        }
        if (!Integer.valueOf(OrderStatus.PENDING).equals(locked.getStatus())) return false;
        LocalDateTime paidAt = Objects.requireNonNullElseGet(message.getPaidAt(), LocalDateTime::now);
        if (paymentHasExpired(locked, paidAt)) {
            if (orderMapper.transitionStatus(locked.getId(), OrderStatus.PENDING, OrderStatus.CANCELLED)) {
                publishCancellation(locked);
                requestCompensationRefund(locked, "订单超过支付时限后收款");
            }
            return false;
        }
        if (!orderMapper.transitionStatus(locked.getId(), OrderStatus.PENDING, OrderStatus.PAID)) return false;
        List<Long> spuIds = itemMapper.selectList(new LambdaQueryWrapper<OrderItem>()
                        .select(OrderItem::getSpuId).eq(OrderItem::getOrderId, order.getId())).stream()
                .map(OrderItem::getSpuId).filter(Objects::nonNull).distinct().toList();
        if (!spuIds.isEmpty()) {
            long occurredAt = message.getPaidAt() == null ? System.currentTimeMillis()
                    : message.getPaidAt().atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
            outboxService.enqueue("order", order.getOrderNo(), RecommendationSignal.TOPIC,
                    new RecommendationSignal(order.getOrderNo(), RecommendationSignal.Type.PAID,
                            order.getUserId(), spuIds, null, occurredAt));
        }
        return true;
    }

    @Override
    @Transactional
    public void applyInventoryCompensation(OrderPaidMessage message) {
        if (message == null || message.getOrderNo() == null || message.getStatus() == null) {
            return;
        }
        Order order = lockOrderByNumber(message.getOrderNo());
        if (order == null || !OrderTransactionCoordinator.shouldApplyInventoryCompensation(
                order.getStatus(), message.getStatus())) return;

        int previous = order.getStatus();
        if (orderMapper.transitionStatus(order.getId(), previous, OrderStatus.CANCELLED)) {
            publishCancellation(order);
            if (previous == OrderStatus.PAID) {
                requestCompensationRefund(order, "支付成功后确认库存不足");
            }
        }
    }

    private Order lockOrderByNumber(String orderNo) {
        return orderMapper.selectOne(new LambdaQueryWrapper<Order>()
                .eq(Order::getOrderNo, orderNo).last("FOR UPDATE"));
    }

    private void requestCompensationRefund(Order order, String reason) {
        if (Boolean.TRUE.equals(order.getPaymentRefundRequired())) return;
        orderMapper.markCompensationRefundRequired(order.getId());
        enqueueCompensationRefund(order, reason);
    }

    private void enqueueCompensationRefund(Order order, String reason) {
        outboxService.enqueue("order", order.getOrderNo(), CompensationRefundRequest.TOPIC,
                new CompensationRefundRequest(order.getOrderNo(), reason));
    }

    @Override
    @Transactional
    public void retryCompensationRefund(Long id) {
        Order order = orderMapper.selectOne(new LambdaQueryWrapper<Order>().eq(Order::getId, id).last("FOR UPDATE"));
        if (order == null) throw new BusinessException(OrderErrorCode.ORDER_NOT_FOUND);
        if (!Integer.valueOf(OrderStatus.CANCELLED).equals(order.getStatus())
                || !Boolean.TRUE.equals(order.getPaymentRefundRequired())) {
            throw new BusinessException(OrderErrorCode.ORDER_NO_COMPENSATION_REFUND);
        }
        outboxService.enqueue("order", order.getOrderNo(), CompensationRefundRequest.TOPIC,
                new CompensationRefundRequest(order.getOrderNo(), "管理员重试订单补偿退款", true));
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

    private void ensureMerchantOwnsOrder(Order order, String userType, Long merchantId) {
        if ("merchant".equals(userType)) {
            merchantScope.requireEntireOwnership(merchantId, order.getId());
        }
    }

    private void validateStatusTransition(Integer currentStatus, Integer targetStatus) {
        if (Objects.equals(currentStatus, targetStatus)) {
            return;
        }
        if (currentStatus == null || targetStatus == null) {
            throw new BusinessException(OrderErrorCode.ORDER_FORBIDDEN);
        }
        if (currentStatus == OrderStatus.PENDING && targetStatus == OrderStatus.CANCELLED) {
            return;
        }
        throw new BusinessException(OrderErrorCode.ORDER_FORBIDDEN);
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

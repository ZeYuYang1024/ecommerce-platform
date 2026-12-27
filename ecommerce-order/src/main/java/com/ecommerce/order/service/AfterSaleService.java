package com.ecommerce.order.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ecommerce.common.constant.OrderStatus;
import com.ecommerce.common.checkout.CheckoutV2.RefundEvidence;
import com.ecommerce.order.settlement.CheckoutLedger;
import com.ecommerce.common.dto.AfterSaleRefundRequest;
import com.ecommerce.common.dto.ManualRefundCommand;
import com.ecommerce.common.dto.OrderInventoryMessage;
import com.ecommerce.common.dto.OrderItemMessage;
import com.ecommerce.common.dto.OrderRefundedMessage;
import com.ecommerce.common.dto.SkuBatchVO;
import com.ecommerce.common.outbox.OutboxQuery;
import com.ecommerce.common.outbox.OutboxService;
import com.ecommerce.common.result.BusinessException;
import com.ecommerce.common.util.SnowflakeUtils;
import com.ecommerce.order.aftersale.OrderAfterSales;
import com.ecommerce.order.aftersale.interop.RefundShippingInterlock;
import com.ecommerce.order.client.ProductSpuClient;
import com.ecommerce.order.common.OrderErrorCode;
import com.ecommerce.order.entity.AfterSale;
import com.ecommerce.order.entity.Order;
import com.ecommerce.order.entity.OrderItem;
import com.ecommerce.order.fulfillment.evidence.ShippingEvidence;
import com.ecommerce.order.mapper.AfterSaleMapper;
import com.ecommerce.order.mapper.OrderItemMapper;
import com.ecommerce.order.mapper.OrderMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;

@Slf4j
@Service
@RequiredArgsConstructor
public class AfterSaleService implements OrderAfterSales, OrderAfterSales.Manual, OrderAfterSales.Outcomes {
    public static final String RELEASE_TOPIC = "after-sale-stock-release";

    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private CheckoutLedger ledger;

    private final OrderMapper orders;
    private final OrderItemMapper items;
    private final AfterSaleMapper cases;
    private final ShippingEvidence shippingEvidence;
    private final RefundShippingInterlock refundInterlock;
    private final ProductSpuClient catalog;
    private final OutboxService outbox;

    @Override
    public BuyerStatus buyerStatus(Long userId, String orderNo) {
        Order order = requireBuyer(findOrder(orderNo, false), userId);
        AfterSale application = findCase(order.getId());
        return new BuyerStatus(application == null && eligible(order), application, remainingAmount(order));
    }

    @Override
    @Transactional
    public AfterSale apply(Long userId, String orderNo, String reason) {
        Order order = requireBuyer(findOrder(orderNo, true), userId);
        AfterSale existing = findCase(order.getId());
        if (existing != null) return existing;
        if (!eligible(order)) throw new BusinessException(OrderErrorCode.AFTER_SALE_NOT_ELIGIBLE);

        AfterSale application = new AfterSale();
        application.setId(SnowflakeUtils.nextId());
        application.setOrderId(order.getId());
        application.setOrderNo(order.getOrderNo());
        application.setUserId(userId);
        application.setMerchantId(resolveMerchant(order.getId()));
        application.setAmount(remainingAmount(order));
        application.setReason(reason.trim());
        application.setStatus(AfterSale.Status.PENDING);
        application.setCreatedAt(LocalDateTime.now());
        application.setUpdatedAt(application.getCreatedAt());
        cases.insert(application);
        return application;
    }

    @Override
    public Page<AfterSale> list(Long merchantId, AfterSale.Status status, int page, int size) {
        return cases.selectPage(new Page<>(page, size), new LambdaQueryWrapper<AfterSale>()
                .eq(merchantId != null, AfterSale::getMerchantId, merchantId)
                .eq(status != null, AfterSale::getStatus, status)
                .orderByDesc(AfterSale::getId));
    }

    @Override
    @Transactional
    public AfterSale review(Long merchantId, Long id, boolean approved, String reviewNote) {
        AfterSale application = cases.selectOne(new LambdaQueryWrapper<AfterSale>()
                .eq(AfterSale::getId, id).last("FOR UPDATE"));
        if (application == null || (merchantId != null && !merchantId.equals(application.getMerchantId()))) {
            throw new BusinessException(OrderErrorCode.AFTER_SALE_NOT_FOUND);
        }
        if (application.getStatus() != AfterSale.Status.PENDING) {
            throw new BusinessException(OrderErrorCode.AFTER_SALE_ALREADY_REVIEWED);
        }
        if (!approved && (reviewNote == null || reviewNote.isBlank())) {
            throw new BusinessException(OrderErrorCode.AFTER_SALE_REVIEW_NOTE_REQUIRED);
        }

        application.setReviewNote(reviewNote == null ? null : reviewNote.trim());
        if (approved) {
            requestRefund(application);
        } else {
            application.setStatus(AfterSale.Status.REJECTED);
            update(application);
        }
        return application;
    }

    @Override
    @Transactional
    public AfterSale retryRefund(Long id) {
        AfterSale existing = cases.selectById(id);
        if (existing == null) throw new BusinessException(OrderErrorCode.AFTER_SALE_NOT_FOUND);
        Order order = findOrder(existing.getOrderNo(), true);
        AfterSale application = findCase(order.getId(), true);
        if (application == null || application.getStatus() != AfterSale.Status.FAILED) {
            throw new BusinessException(OrderErrorCode.AFTER_SALE_NOT_FAILED);
        }
        if (!eligible(order) && !Objects.equals(order.getStatus(), OrderStatus.REFUNDED)) {
            throw new BusinessException(OrderErrorCode.AFTER_SALE_NOT_ELIGIBLE);
        }
        if (Objects.equals(order.getStatus(), OrderStatus.PAID)) application.setAmount(remainingAmount(order));
        requestRefund(application);
        return application;
    }

    private void requestRefund(AfterSale application) {
        application.setRefundAttempt(application.getRefundAttempt() + 1);
        application.setStatus(AfterSale.Status.REFUNDING);
        application.setFailureReason(null);
        update(application);
        if (ledger != null) ledger.request(application.getOrderNo(),
                application.getId() + ":" + application.getRefundAttempt(), application.getAmount());
        outbox.enqueue("after-sale", application.getOrderNo(), AfterSaleRefundRequest.TOPIC,
                new AfterSaleRefundRequest(application.getId(), application.getOrderId(), application.getOrderNo(),
                        application.getUserId(), application.getReason(), application.getRefundAttempt(),
                        application.getAmount()));
    }

    private static final String REJECTED_MANUAL_REFUND = "manual-refund-rejected";

    private static final class RejectedManualRefund extends BusinessException {
        private RejectedManualRefund() {
            super(OrderErrorCode.MANUAL_REFUND_INVALID);
        }
    }

    @Override
    @Transactional(noRollbackFor = RejectedManualRefund.class)
    public void requestManualRefund(String orderNo, ManualRefundCommand command) {
        Order order = findOrder(orderNo, true);
        String key = orderNo + ":" + command.requestId();
        if (hasManualRefundRecord(key, REJECTED_MANUAL_REFUND)) throw new RejectedManualRefund();
        if (Objects.equals(key, order.getManualRefundKey()) ||
                hasManualRefundRecord(key, AfterSaleRefundRequest.TOPIC)) return;

        if (refundInterlock.blocksShipping(order.getId(), order.getManualRefundKey())) {
            throw new BusinessException(OrderErrorCode.MANUAL_REFUND_IN_PROGRESS);
        }

        BigDecimal remaining = remainingAmount(order);
        BigDecimal amount = command.amount() == null ? remaining : command.amount();
        // Payment has already checked capture. A full manual refund may precede delivery of order-paid.
        boolean captureNotYetApplied = Objects.equals(order.getStatus(), OrderStatus.PENDING)
                && amount.compareTo(remaining) == 0
                && !shippingEvidence.reconcileClaimsAndCheckShipping(order.getId());
        boolean validStatus = command.afterShipment()
                ? Objects.equals(order.getStatus(), OrderStatus.SHIPPED) || Objects.equals(order.getStatus(), OrderStatus.COMPLETED)
                : eligible(order) || captureNotYetApplied;
        if (!validStatus || amount.signum() < 0 || amount.compareTo(remaining) > 0
                || (amount.signum() == 0 && !paidWithOnlyPoints(order))) {
            outbox.recordCompleted("manual-refund", key, REJECTED_MANUAL_REFUND, OrderErrorCode.MANUAL_REFUND_INVALID.getMessage());
            throw new RejectedManualRefund();
        }

        if (ledger != null) ledger.request(orderNo, key, amount);
        orders.setManualRefundKey(order.getId(), key);
        outbox.enqueue("manual-refund", key, AfterSaleRefundRequest.TOPIC,
                new AfterSaleRefundRequest(null, order.getId(), orderNo, order.getUserId(), command.reason(),
                        0, amount, key));
    }

    @Override
    public String manualRefundState(String orderNo, String requestId) {
        String key = orderNo + ":" + requestId;
        if (hasManualRefundRecord(key, REJECTED_MANUAL_REFUND)) return "REJECTED";
        if (hasManualRefundRecord(key, AfterSaleRefundRequest.TOPIC)) return "PENDING";
        return "UNKNOWN";
    }

    private boolean hasManualRefundRecord(String key, String topic) {
        return !outbox.queryMessages(new OutboxQuery("manual-refund", topic, null, key), 1, 1).getRecords().isEmpty();
    }

    @Override
    @Transactional
    public void finish(OrderRefundedMessage result) {
        Order order = lookupOrder(result.getOrderNo(), true);
        if (order == null) {
            finishMissingOrder(result);
            return;
        }
        if (ledger != null && ledger.managed(order.getOrderNo())) {
            ledger.inbox(order.getOrderNo(), result);
            if (!"FAILED".equals(result.getRefundStatus()) || !Objects.equals(order.getUserId(), result.getUserId())) return;
        }
        applyResult(result, order, false);
    }

    @Transactional
    public void verifiedRefund(RefundEvidence evidence) {
        Order order = lookupOrder(evidence.orderNo(), true);
        if (order == null || !ledger.managed(order.getOrderNo())) throw new IllegalStateException();
        var prior = ledger.lock(order.getOrderNo());
        if (prior.refundNos().contains(evidence.refundNo())) {
            ledger.verifyReplay(evidence);
            return;
        }
        var association = evidence.associations().stream()
                .filter(a -> ledger.matches(order, evidence, a))
                .findFirst().orElseThrow();
        if (association.afterSaleId() != null) {
            var application = findCase(order.getId(), true);
            if (application == null || !application.getId().equals(association.afterSaleId())
                    || !Objects.equals(application.getRefundAttempt(), association.refundAttempt())
                    || evidence.refundType() != com.ecommerce.common.checkout.CheckoutV2.RefundType.FULL)
                throw new IllegalStateException();
        }
        ledger.change(order, false, false, evidence, association.origin());
        var result = new OrderRefundedMessage(evidence.refundNo(), evidence.orderNo(), evidence.userId(),
                evidence.refundAmount(), evidence.refundType().name(), evidence.refundStatus(), null, null,
                association.afterSaleId(), null, association.refundAttempt(), evidence.cumulativeRefundAmount(),
                association.manualRefundKey());
        applyResult(result, order, true);
    }

    private void applyResult(OrderRefundedMessage result, Order order, boolean verified) {
        AfterSale application = findCase(order.getId(), true);
        boolean manual = result.getManualRefundKey() != null
                && Objects.equals(result.getManualRefundKey(), order.getManualRefundKey());
        if (manual) {
            orders.setManualRefundKey(order.getId(), null);
        }
        boolean correlated = result.getAfterSaleId() != null;
        if (correlated && (application == null || !application.getId().equals(result.getAfterSaleId()))) {
            log.error("Refund outcome has no matching application: orderNo={}, refundNo={}, afterSaleId={}",
                    result.getOrderNo(), result.getRefundNo(), result.getAfterSaleId());
            return;
        }
        if (correlated && application.getStatus() == AfterSale.Status.REFUNDED) return;
        boolean currentAttempt = correlated && application.getStatus() == AfterSale.Status.REFUNDING
                && application.getRefundAttempt() == Objects.requireNonNullElse(result.getRefundAttempt(), 0);
        if (!"SUCCESS".equals(result.getRefundStatus())) {
            if (currentAttempt) fail(application, result.getFailureReason());
            return;
        }
        if (!correlated && isExpectedPartial(result, order)) {
            rememberRefundAmount(order, result.cumulativeAmount());
            return;
        }
        boolean cancelled = Objects.equals(order.getStatus(), OrderStatus.CANCELLED);
        if (!matchesFullRefund(result, order.getUserId(), order.getTotalAmount(),
                cancelled || paidWithOnlyPoints(order))) {
            log.error("Refund outcome violates type, amount or buyer: orderNo={}, refundNo={}, type={}, amount={}",
                    result.getOrderNo(), result.getRefundNo(), result.getRefundType(), result.getRefundAmount());
            if (currentAttempt) fail(application, "退款结果的类型、金额或买家与订单不一致");
            return;
        }

        rememberRefundAmount(order, result.cumulativeAmount());
        if (Objects.equals(order.getStatus(), OrderStatus.REFUNDED)) {
            recordRefund(application, result, null);
            return;
        }
        if (cancelled) {
            if (!orders.transitionStatus(order.getId(), OrderStatus.CANCELLED, OrderStatus.REFUNDED) && verified)
                throw new IllegalStateException();
            recordRefund(application, result, null);
            return;
        }
        Integer current = order.getStatus();
        boolean shippedManualRefund = manual && (Objects.equals(current, OrderStatus.SHIPPED)
                || Objects.equals(current, OrderStatus.COMPLETED));
        boolean migrated = shippedManualRefund
                ? orders.transitionStatus(order.getId(), current, OrderStatus.REFUNDED)
                : (Objects.equals(current, OrderStatus.PAID) || Objects.equals(current, OrderStatus.PENDING))
                && orders.transitionStatus(order.getId(), current, OrderStatus.REFUNDED);
        if (!migrated) {
            if (verified) throw new IllegalStateException();
            log.error("Refund succeeded but order state could not be migrated: orderNo={}, refundNo={}, orderStatus={}",
                    result.getOrderNo(), result.getRefundNo(), order.getStatus());
            recordRefund(application, result, "退款已成功，订单状态迁移失败，库存未自动释放");
            return;
        }
        if (!shippedManualRefund && shippingEvidence.reconcileClaimsAndCheckShipping(order.getId())) {
            log.error("Refund succeeded with a shipment claim present: orderNo={}, refundNo={}",
                    result.getOrderNo(), result.getRefundNo());
            recordRefund(application, result, "退款已成功，订单存在发货记录，库存未自动释放");
            return;
        }

        recordRefund(application, result, null);
        if (shippedManualRefund) return;
        List<OrderItemMessage> release = orderItems(order.getId()).stream()
                .map(item -> new OrderItemMessage(item.getSkuId(), item.getQuantity())).toList();
        outbox.enqueue("after-sale", order.getOrderNo(), RELEASE_TOPIC,
                new OrderInventoryMessage(order.getOrderNo(), release));
    }

    private void finishMissingOrder(OrderRefundedMessage result) {
        log.error("Refund outcome has no matching order: orderNo={}, refundNo={}", result.getOrderNo(), result.getRefundNo());
        if (result.getAfterSaleId() == null) return;
        AfterSale application = cases.selectOne(new LambdaQueryWrapper<AfterSale>()
                .eq(AfterSale::getId, result.getAfterSaleId())
                .eq(AfterSale::getOrderNo, result.getOrderNo()).last("FOR UPDATE"));
        if (application == null || application.getStatus() != AfterSale.Status.REFUNDING
                || application.getRefundAttempt() != Objects.requireNonNullElse(result.getRefundAttempt(), 0)) return;
        if ("SUCCESS".equals(result.getRefundStatus()) && result.getRefundAmount() != null
                && result.getRefundAmount().compareTo(application.getAmount()) == 0
                && matchesFullRefund(result, application.getUserId(), result.cumulativeAmount(), true)) {
            recordRefund(application, result, "退款已成功，订单不存在，库存未自动释放");
        } else {
            fail(application, "无法核对退款结果，订单不存在");
        }
    }

    private boolean isExpectedPartial(OrderRefundedMessage result, Order order) {
        return "PARTIAL".equals(result.getRefundType()) && Objects.equals(result.getUserId(), order.getUserId())
                && result.getRefundAmount() != null && order.getTotalAmount() != null
                && result.getRefundAmount().signum() > 0 && result.cumulativeAmount().compareTo(result.getRefundAmount()) >= 0
                && result.cumulativeAmount().compareTo(order.getTotalAmount()) < 0;
    }

    private boolean matchesFullRefund(OrderRefundedMessage result, Long userId, BigDecimal total, boolean allowZero) {
        return "FULL".equals(result.getRefundType()) && Objects.equals(result.getUserId(), userId)
                && total != null && (total.signum() > 0 || (allowZero && total.signum() == 0))
                && result.getRefundAmount() != null
                && result.getRefundAmount().signum() >= 0 && result.getRefundAmount().compareTo(total) <= 0
                && total.compareTo(result.cumulativeAmount()) == 0
                && result.getRefundNo() != null && !result.getRefundNo().isBlank();
    }

    private void recordRefund(AfterSale application, OrderRefundedMessage result, String warning) {
        if (application == null || application.getStatus() == AfterSale.Status.REJECTED
                || application.getStatus() == AfterSale.Status.REFUNDED) return;
        application.setStatus(AfterSale.Status.REFUNDED);
        application.setRefundNo(result.getRefundNo());
        application.setFailureReason(warning);
        update(application);
    }

    private void fail(AfterSale application, String reason) {
        application.setStatus(AfterSale.Status.FAILED);
        application.setFailureReason(reason == null ? "退款处理失败" : reason);
        update(application);
    }

    private void update(AfterSale application) {
        application.setUpdatedAt(LocalDateTime.now());
        cases.updateById(application);
    }

    private Order findOrder(String orderNo, boolean lock) {
        Order order = lookupOrder(orderNo, lock);
        if (order == null) throw new BusinessException(OrderErrorCode.ORDER_NOT_FOUND);
        return order;
    }

    private Order lookupOrder(String orderNo, boolean lock) {
        return orders.selectOne(new LambdaQueryWrapper<Order>()
                .eq(Order::getOrderNo, orderNo).last(lock, "FOR UPDATE"));
    }

    private Order requireBuyer(Order order, Long userId) {
        if (!order.getUserId().equals(userId)) throw new BusinessException(OrderErrorCode.ORDER_NOT_FOUND);
        return order;
    }

    private AfterSale findCase(Long orderId) {
        return findCase(orderId, false);
    }

    private AfterSale findCase(Long orderId, boolean lock) {
        return cases.selectOne(new LambdaQueryWrapper<AfterSale>()
                .eq(AfterSale::getOrderId, orderId).last(lock, "FOR UPDATE"));
    }

    private BigDecimal remainingAmount(Order order) {
        if (order.getTotalAmount() == null) return BigDecimal.ZERO;
        return order.getTotalAmount().subtract(Objects.requireNonNullElse(order.getRefundedAmount(), BigDecimal.ZERO))
                .max(BigDecimal.ZERO);
    }

    private void rememberRefundAmount(Order order, BigDecimal amount) {
        BigDecimal previous = Objects.requireNonNullElse(order.getRefundedAmount(), BigDecimal.ZERO);
        if (amount.compareTo(previous) > 0) {
            orders.recordRefundedAmount(order.getId(), amount);
        }
    }

    private boolean eligible(Order order) {
        return Objects.equals(order.getStatus(), OrderStatus.PAID) && order.getTotalAmount() != null
                && order.getManualRefundKey() == null
                && (remainingAmount(order).signum() > 0 || paidWithOnlyPoints(order))
                && !shippingEvidence.reconcileClaimsAndCheckShipping(order.getId());
    }

    private boolean paidWithOnlyPoints(Order order) {
        return order.getTotalAmount() != null && order.getTotalAmount().signum() == 0
                && order.getPointsUsed() != null && order.getPointsUsed() > 0;
    }

    private List<OrderItem> orderItems(Long orderId) {
        return items.selectList(new LambdaQueryWrapper<OrderItem>().eq(OrderItem::getOrderId, orderId));
    }

    private Long resolveMerchant(Long orderId) {
        List<OrderItem> orderRows = orderItems(orderId);
        if (!orderRows.isEmpty() && orderRows.stream().allMatch(row -> Boolean.TRUE.equals(row.getMerchantScopeRecorded()))) {
            List<Long> owners = orderRows.stream().map(OrderItem::getMerchantId).distinct().toList();
            return owners.size() == 1 ? owners.getFirst() : null;
        }
        List<Long> skuIds = orderRows.stream().map(OrderItem::getSkuId).distinct().toList();
        if (skuIds.isEmpty() || skuIds.contains(null)) return null;
        var reply = catalog.batchQuerySkus(skuIds);
        if (reply == null || reply.getCode() != 200 || reply.getData() == null) {
            throw new BusinessException(OrderErrorCode.AFTER_SALE_CATALOG_UNAVAILABLE);
        }
        List<SkuBatchVO> rows = reply.getData();
        if (!rows.stream().map(SkuBatchVO::getSkuId).toList().containsAll(skuIds)) return null;
        List<Long> merchants = rows.stream().map(SkuBatchVO::getMerchantId).distinct().toList();
        // Platform orders, mixed baskets and retired SKUs go to the platform queue.
        return merchants.size() == 1 ? merchants.getFirst() : null;
    }
}

package com.ecommerce.payment.service.impl;

import com.ecommerce.common.constant.OrderStatus;
import com.ecommerce.common.dto.ReconOrderVO;
import com.ecommerce.payment.entity.Payment;
import com.ecommerce.payment.entity.Refund;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;
import java.util.Set;

final class ReconciliationMatcher {

    private ReconciliationMatcher() {}

    record Match(String status, String reason) {}

    static Match compare(ReconOrderVO order, Payment payment, List<Refund> refunds, LocalDateTime graceStart) {
        if (order == null) return payment == null
                ? new Match("REFUND_ONLY", "退款缺少原订单和支付记录")
                : new Match("PAYMENT_ONLY", "缺少订单记录");
        Integer status = order.getStatus();
        boolean unpaidOrder = Objects.equals(status, OrderStatus.PENDING) || Objects.equals(status, OrderStatus.CANCELLED);
        boolean captured = payment != null && Set.of(1, 3).contains(Objects.requireNonNullElse(payment.getStatus(), -1));
        if (!captured) {
            if (!refunds.isEmpty()) return new Match("STATUS_MISMATCH", "退款缺少原支付记录");
            return unpaidOrder ? new Match("NOT_REQUIRED", "订单未收款")
                    : new Match(payment == null ? "ORDER_ONLY" : "STATUS_MISMATCH", "订单缺少成功支付");
        }
        if (order.getAmount() == null || payment.getAmount() == null || order.getAmount().compareTo(payment.getAmount()) != 0) {
            return new Match("AMOUNT_MISMATCH", "订单金额=" + order.getAmount() + " 支付金额=" + payment.getAmount());
        }

        BigDecimal refunded = refunds.stream().map(Refund::getAmount).reduce(BigDecimal.ZERO, BigDecimal::add);
        boolean fullyRefunded = Integer.valueOf(3).equals(payment.getStatus());
        if (refunded.signum() < 0 || refunded.compareTo(payment.getAmount()) > 0
                || (fullyRefunded && (refunds.isEmpty() || refunded.compareTo(payment.getAmount()) != 0))
                || (!fullyRefunded && refunded.signum() > 0 && refunded.compareTo(payment.getAmount()) == 0)) {
            return new Match("AMOUNT_MISMATCH", "支付状态与成功退款流水金额不一致");
        }
        boolean refundTerminalOrder = Objects.equals(status, OrderStatus.REFUNDED)
                || Objects.equals(status, OrderStatus.CANCELLED);
        if ((refundTerminalOrder && fullyRefunded)
                || (!fullyRefunded && Set.of(OrderStatus.PAID, OrderStatus.SHIPPED, OrderStatus.COMPLETED)
                .contains(Objects.requireNonNullElse(status, -1)))) {
            return new Match("MATCHED", null);
        }
        boolean recent = (payment.getPaidAt() != null && payment.getPaidAt().isAfter(graceStart))
                || (order.getUpdatedAt() != null && order.getUpdatedAt().isAfter(graceStart))
                || refunds.stream().anyMatch(refund -> refund.getCreatedAt() != null && refund.getCreatedAt().isAfter(graceStart));
        return recent ? new Match("PROCESSING", "支付或退款结果等待订单同步")
                : new Match("STATUS_MISMATCH", "支付或退款状态与订单状态不一致");
    }
}

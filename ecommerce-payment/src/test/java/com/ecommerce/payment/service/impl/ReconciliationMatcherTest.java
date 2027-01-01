package com.ecommerce.payment.service.impl;

import com.ecommerce.common.constant.OrderStatus;
import com.ecommerce.common.dto.ReconOrderVO;
import com.ecommerce.payment.entity.Payment;
import com.ecommerce.payment.entity.Refund;
import com.ecommerce.payment.service.impl.ReconciliationMatcher.Match;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static com.ecommerce.payment.service.impl.ReconciliationMatcher.compare;
import static org.junit.jupiter.api.Assertions.assertEquals;

class ReconciliationMatcherTest {

    private static final LocalDateTime GRACE_START = LocalDateTime.of(2026, 1, 1, 12, 0);
    private static final Match MATCHED = new Match("MATCHED", null);
    private static final Match REFUND_MISMATCH = new Match("AMOUNT_MISMATCH", "支付状态与成功退款流水金额不一致");

    @Test
    void identifiesMissingRecords() {
        assertEquals(new Match("REFUND_ONLY", "退款缺少原订单和支付记录"),
                compare(null, null, List.of(refund(10)), GRACE_START));
        assertEquals(new Match("PAYMENT_ONLY", "缺少订单记录"),
                compare(null, payment(1), List.of(), GRACE_START));
        assertEquals(new Match("ORDER_ONLY", "订单缺少成功支付"),
                compare(order(OrderStatus.PAID), null, List.of(), GRACE_START));
    }

    @Test
    void distinguishesUnpaidOrdersFromMissingSuccessfulPayments() {
        assertEquals(new Match("NOT_REQUIRED", "订单未收款"),
                compare(order(OrderStatus.PENDING), null, List.of(), GRACE_START));
        assertEquals(new Match("NOT_REQUIRED", "订单未收款"),
                compare(order(OrderStatus.CANCELLED), payment(0), List.of(), GRACE_START));
        assertEquals(new Match("STATUS_MISMATCH", "订单缺少成功支付"),
                compare(order(OrderStatus.PAID), payment(0), List.of(), GRACE_START));
        assertEquals(new Match("STATUS_MISMATCH", "退款缺少原支付记录"),
                compare(order(OrderStatus.CANCELLED), payment(0), List.of(refund(10)), GRACE_START));
    }

    @Test
    void reportsOrderAmountMismatchBeforeExcessRefund() {
        ReconOrderVO order = order(OrderStatus.PAID);
        order.setAmount(new BigDecimal("90.00"));
        assertEquals(new Match("AMOUNT_MISMATCH", "订单金额=90.00 支付金额=100"),
                compare(order, payment(1), List.of(refund(101)), GRACE_START));
    }

    @Test
    void matchesPartialAndFullRefundsAgainstPaymentStatus() {
        assertEquals(MATCHED, compare(order(OrderStatus.PAID), payment(1), List.of(refund(40)), GRACE_START));
        List<Refund> full = List.of(refund(40), refund(60));
        assertEquals(MATCHED, compare(order(OrderStatus.REFUNDED), payment(3), full, GRACE_START));
        assertEquals(MATCHED, compare(order(OrderStatus.CANCELLED), payment(3), full, GRACE_START));
        assertEquals(REFUND_MISMATCH, compare(order(OrderStatus.PAID), payment(1), full, GRACE_START));
        assertEquals(REFUND_MISMATCH,
                compare(order(OrderStatus.REFUNDED), payment(3), List.of(refund(40)), GRACE_START));
        assertEquals(REFUND_MISMATCH,
                compare(order(OrderStatus.PAID), payment(1), List.of(refund(60), refund(41)), GRACE_START));
    }

    enum Timestamp { PAID_AT, ORDER_UPDATED_AT, REFUND_CREATED_AT }

    @ParameterizedTest
    @EnumSource(Timestamp.class)
    void gracePeriodExcludesExactThreshold(Timestamp source) {
        assertEquals(new Match("STATUS_MISMATCH", "支付或退款状态与订单状态不一致"),
                compareWithTimestamp(source, GRACE_START));
    }

    @ParameterizedTest
    @EnumSource(Timestamp.class)
    void gracePeriodIncludesOneNanosecondAfterThreshold(Timestamp source) {
        assertEquals(new Match("PROCESSING", "支付或退款结果等待订单同步"),
                compareWithTimestamp(source, GRACE_START.plusNanos(1)));
    }

    private Match compareWithTimestamp(Timestamp source, LocalDateTime time) {
        ReconOrderVO order = order(OrderStatus.PENDING);
        Payment payment = payment(1);
        Refund refund = refund(10);
        switch (source) {
            case PAID_AT -> payment.setPaidAt(time);
            case ORDER_UPDATED_AT -> order.setUpdatedAt(time);
            case REFUND_CREATED_AT -> refund.setCreatedAt(time);
        }
        return compare(order, payment, List.of(refund), GRACE_START);
    }

    private ReconOrderVO order(int status) {
        ReconOrderVO order = new ReconOrderVO();
        order.setStatus(status);
        order.setAmount(new BigDecimal("100.00"));
        return order;
    }

    private Payment payment(int status) {
        Payment payment = new Payment();
        payment.setStatus(status);
        payment.setAmount(BigDecimal.valueOf(100));
        return payment;
    }

    private Refund refund(int amount) {
        Refund refund = new Refund();
        refund.setAmount(BigDecimal.valueOf(amount));
        return refund;
    }
}

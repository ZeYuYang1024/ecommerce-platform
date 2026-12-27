package com.ecommerce.order.settlement;

import com.ecommerce.common.checkout.CheckoutV2.*;
import com.ecommerce.order.entity.Order;

import lombok.RequiredArgsConstructor;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.util.*;

@Service
@ActiveCheckout
@RequiredArgsConstructor
@Transactional(propagation = Propagation.MANDATORY)
public class CheckoutLedger {
    private final JdbcTemplate db;
    private final JsonMapper json;

    public boolean managed(String no) {
        return db.queryForObject(
                        "select count(*) from checkout_route where order_no=? and origin='V2'",
                        Integer.class,
                        no)
                == 1;
    }

    public void begin(Order o, String id) {
        Outcome first =
                new Outcome(
                        o.getOrderNo(),
                        id,
                        o.getUserId(),
                        1,
                        Target.WAITING,
                        false,
                        false,
                        false,
                        o.getUserCouponId(),
                        o.getPointsUsed(),
                        o.getTotalAmount(),
                        null,
                        BigDecimal.ZERO,
                        false,
                        Set.of());
        db.update(
                "insert into checkout_outcome(order_no,intent_id,revision,payload) values(?,?,1,?)",
                o.getOrderNo(),
                id,
                json.writeValueAsString(first));
        notifyBoth(first);
    }

    public Outcome lock(String no) {
        return json.readValue(
                db.queryForObject(
                        "select payload from checkout_outcome where order_no=? for update",
                        String.class,
                        no),
                Outcome.class);
    }

    public void request(String no, String key, BigDecimal amount) {
        if (managed(no))
            db.update("insert into checkout_refund_request values(?,?,?)", no, key, amount);
    }

    public boolean matches(Order order, RefundEvidence e, Association a) {
        var m =
                json.readValue(
                        e.originalMessage(), com.ecommerce.common.dto.OrderRefundedMessage.class);
        Integer attempt =
                Integer.valueOf(0).equals(m.getRefundAttempt()) ? null : m.getRefundAttempt();
        if (!e.refundNo().equals(m.getRefundNo())
                || !e.orderNo().equals(m.getOrderNo())
                || !Objects.equals(e.userId(), m.getUserId())
                || !"SUCCESS".equals(m.getRefundStatus())
                || !e.refundType().name().equals(m.getRefundType())
                || e.refundAmount().compareTo(m.getRefundAmount()) != 0
                || e.cumulativeRefundAmount().compareTo(m.cumulativeAmount()) != 0
                || !order.getOrderNo().equals(e.orderNo())
                || !order.getUserId().equals(e.userId())
                || order.getTotalAmount().compareTo(e.paidAmount()) != 0
                || !e.associations().contains(a)
                || !Objects.equals(a.afterSaleId(), m.getAfterSaleId())
                || !Objects.equals(a.manualRefundKey(), m.getManualRefundKey())
                || !Objects.equals(a.refundAttempt(), attempt)) return false;
        if ("COMPENSATION".equals(a.origin())) {
            return a.manualRefundKey() == null
                    && a.afterSaleId() == null
                    && m.getRefundAttempt() == null
                    && a.requestKey().equals(e.orderNo())
                    && ("compensation-refund:" + e.orderNo()).equals(m.getIdempotencyKey())
                    && Boolean.TRUE.equals(order.getPaymentRefundRequired())
                    && e.refundType() == RefundType.FULL
                    && lock(order.getOrderNo()).cancelledOnce();
        }
        if (a.manualRefundKey() == null && a.afterSaleId() == null) return false;
        if (!a.requestKey().equals(m.getIdempotencyKey())
                && !a.requestKey().equals(m.getManualRefundKey())
                && !(m.getAfterSaleId() != null
                        && a.requestKey()
                                .equals(
                                        m.getAfterSaleId()
                                                + (attempt == null ? "" : ":" + attempt))))
            return false;
        if (a.manualRefundKey() != null && a.afterSaleId() != null) return false;
        String key =
                a.manualRefundKey() == null
                        ? a.afterSaleId() + ":" + a.refundAttempt()
                        : a.manualRefundKey();
        var amounts =
                db.queryForList(
                        "select amount from checkout_refund_request where order_no=? and"
                                + " correlation=?",
                        BigDecimal.class,
                        order.getOrderNo(),
                        key);
        return amounts.size() == 1
                && e.matches(
                        order.getOrderNo(),
                        order.getUserId(),
                        order.getTotalAmount(),
                        amounts.getFirst(),
                        a);
    }

    public void verifyReplay(RefundEvidence e) {
        var original =
                json.readValue(
                        db.queryForObject(
                                "select evidence from checkout_refund where refund_no=?",
                                String.class,
                                e.refundNo()),
                        RefundEvidence.class);
        if (!original.paymentNo().equals(e.paymentNo())
                || !original.orderNo().equals(e.orderNo())
                || original.userId() != e.userId()
                || !original.paidAmount().equals(e.paidAmount())
                || !original.refundAmount().equals(e.refundAmount())
                || !original.cumulativeRefundAmount().equals(e.cumulativeRefundAmount())
                || !e.associations().containsAll(original.associations()))
            throw new IllegalStateException();
    }

    public void inbox(String no, Object message) {
        db.update(
                "insert into checkout_inbox(order_no,payload) values(?,?)",
                no,
                json.writeValueAsString(message));
    }

    private void recordLegacyCancellation(Order order) {
        var rows =
                db.queryForList(
                        """
select generation from checkout_route where origin='LEGACY' and phase='CREATED'
and order_no=? and user_id=? and user_coupon_id=? for update
""",
                        String.class,
                        order.getOrderNo(),
                        order.getUserId(),
                        order.getUserCouponId());
        if (rows.isEmpty()) return;
        boolean paid =
                Objects.equals(order.getStatus(), com.ecommerce.common.constant.OrderStatus.PAID);
        Outcome proof =
                new Outcome(
                        order.getOrderNo(),
                        rows.getFirst(),
                        order.getUserId(),
                        1,
                        paid ? Target.CANCELLED_AFTER_PAY : Target.CANCELLED_UNPAID,
                        paid,
                        true,
                        true,
                        order.getUserCouponId(),
                        order.getPointsUsed(),
                        order.getTotalAmount(),
                        null,
                        BigDecimal.ZERO,
                        false,
                        Set.of());
        db.update(
                "insert into checkout_legacy_cancel values(?,?,?,?,?)",
                order.getOrderNo(),
                order.getUserId(),
                rows.getFirst(),
                order.getUserCouponId(),
                json.writeValueAsString(proof));
    }

    public void change(
            Order order,
            boolean payment,
            boolean cancellation,
            RefundEvidence refund,
            String origin) {
        String no = order.getOrderNo();
        if (!managed(no)) {
            if (cancellation && order.getUserCouponId() != null) recordLegacyCancellation(order);
            return;
        }
        Outcome old = lock(no);
        boolean paid = old.acceptedPaid() || payment,
                cancelled = old.cancelledOnce() || cancellation;
        var nums = new TreeSet<>(old.refundNos());
        BigDecimal total = old.refundTotal();
        if (refund != null) {
            if (!nums.add(refund.refundNo())) return;
            total = total.add(refund.refundAmount());
            if (total.compareTo(refund.cumulativeRefundAmount()) != 0)
                throw new IllegalStateException();
            db.update(
                    "insert into checkout_refund values(?,?,?,?)",
                    refund.refundNo(),
                    no,
                    order.getStatus(),
                    json.writeValueAsString(refund));
        }
        boolean full = !nums.isEmpty() && total.compareTo(old.paidAmount()) == 0;
        Target target =
                cancelled
                        ? (paid ? Target.CANCELLED_AFTER_PAY : Target.CANCELLED_UNPAID)
                        : paid
                                ? Target.PAID
                                : full ? Target.MANUAL_FULL_BEFORE_ACCEPT : Target.WAITING;
        Outcome next =
                new Outcome(
                        no,
                        old.intentId(),
                        old.userId(),
                        old.revision() + 1,
                        target,
                        paid,
                        cancelled,
                        cancelled && old.userCouponId() != null,
                        old.userCouponId(),
                        old.points(),
                        old.paidAmount(),
                        refund == null ? old.refundOrigin() : origin,
                        total,
                        full,
                        nums);
        if (db.update(
                        "update checkout_outcome set revision=?,payload=? where order_no=? and"
                                + " revision=?",
                        next.revision(),
                        json.writeValueAsString(next),
                        no,
                        old.revision())
                != 1) throw new IllegalStateException();
        notifyBoth(next);
    }

    private void notifyBoth(Outcome out) {
        signal(out, "NOTIFY_MEMBER");
        if (out.userCouponId() != null) signal(out, "NOTIFY_COUPON");
    }

    private void signal(Outcome out, String kind) {
        db.update(
                """
                insert into checkout_work(intent_id,kind,target_revision) values(?,?,?)
                on duplicate key update target_revision=greatest(target_revision,?),
                state=if(state='RUNNING','RUNNING','READY'),next_at=now(6)
                """,
                out.intentId(),
                kind,
                out.revision(),
                out.revision());
    }
}

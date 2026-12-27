package com.ecommerce.payment.service;

import com.ecommerce.common.checkout.CheckoutV2;
import com.ecommerce.common.checkout.CheckoutV2.*;
import com.ecommerce.common.dto.AfterSaleRefundRequest;
import com.ecommerce.common.dto.OrderRefundedMessage;
import com.ecommerce.common.outbox.OutboxPayloadSerializer;
import com.ecommerce.payment.client.CheckoutSourceClient;
import com.ecommerce.payment.entity.Payment;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Objects;

@Service
public class RefundLedger {
    private final JdbcTemplate jdbc;
    private final OutboxPayloadSerializer serializer;
    private final CheckoutSourceClient client;
    private final String token;
    private final boolean active;

    public RefundLedger(JdbcTemplate jdbc, OutboxPayloadSerializer serializer, CheckoutSourceClient client,
                        @Value("${checkout.v2.tokens.payment-order-source:}") String token,
                        @Value("${checkout.v2.enabled:false}") boolean enabled,
                        @Value("${checkout.v2.tokens.order-payment-refund:}") String orderToken,
                        @Value("${checkout.v2.tokens.member-payment-refund:}") String memberToken) {
        this.jdbc = jdbc;
        this.serializer = serializer;
        this.client = client;
        this.token = token;
        this.active = enabled;
        checkStartup(orderToken, memberToken);
    }

    private void checkStartup(String orderToken, String memberToken) {
        int tables = jdbc.queryForObject("""
                SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE()
                AND table_name IN ('checkout_payment_gate','checkout_refund_attempt','checkout_refund_evidence')
                """, Integer.class);
        if (!active && token.isEmpty() && orderToken.isEmpty() && memberToken.isEmpty() && tables == 0) {
            return; // Unmigrated legacy installation.
        }
        if (tables != 3) throw new IllegalStateException("Incomplete checkout payment migration");
        var markers = jdbc.queryForList("SELECT guarded FROM checkout_payment_gate WHERE id=1", Boolean.class);
        if (markers.size() != 1) throw new IllegalStateException("Missing checkout payment guard");
        boolean guarded = markers.getFirst();
        if (!guarded && jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM checkout_refund_attempt)
                    OR EXISTS(SELECT 1 FROM checkout_refund_evidence)
                """, Boolean.class)) {
            throw new IllegalStateException("Refund evidence without checkout payment guard");
        }
        if (active) {
            if (!CheckoutV2.authorized(token, token) || !CheckoutV2.authorized(orderToken, orderToken)
                    || !CheckoutV2.authorized(memberToken, memberToken) || token.equals(orderToken)
                    || token.equals(memberToken) || orderToken.equals(memberToken)) {
                throw new IllegalStateException("Missing or reused checkout payment credentials");
            }
            if (!guarded) {
                jdbc.update("UPDATE checkout_payment_gate SET guarded=1 WHERE id=1 AND guarded=0");
                if (!jdbc.queryForObject("SELECT guarded FROM checkout_payment_gate WHERE id=1", Boolean.class)) {
                    throw new IllegalStateException("Failed to persist checkout payment guard");
                }
            }
        } else if (guarded || !token.isEmpty() || !orderToken.isEmpty() || !memberToken.isEmpty()) {
            throw new IllegalStateException("Checkout payment guard inconsistent with configuration");
        }
    }

    @Transactional(propagation = Propagation.NEVER)
    public Source verify(String orderNo, Long buyer) {
        if (!active) return null;
        if (!CheckoutV2.authorized(token, token)) throw new IllegalStateException("Missing payment source credential");
        var reply = client.source(orderNo, token);
        Source s = reply == null || reply.getCode() != 200 ? null : reply.getData();
        if (s == null || !s.orderNo().equals(orderNo) || (buyer != null && buyer != s.userId())
                || !(s.origin() == Origin.V2 ? s.decision() == Decision.COMMIT : s.phase() == Phase.CREATED)) {
            throw new IllegalStateException("Unverified checkout source");
        }
        return s;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public String fullRefundNo(Payment payment) {
        if (!active) return null;
        var numbers = jdbc.queryForList("""
                SELECT refund_no FROM checkout_refund_evidence
                WHERE order_no=? AND payment_no=? AND refund_type='FULL'
                """, String.class, payment.getOrderNo(), payment.getPaymentNo());
        if (numbers.size() > 1) throw new IllegalStateException("Multiple full refund facts");
        return numbers.isEmpty() ? null : numbers.getFirst();
    }

    // The outbox may be purged independently. Never issue another refund for a completed attempt.
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean completed(AfterSaleRefundRequest request) {
        var rows = jdbc.queryForList("""
                SELECT * FROM checkout_refund_attempt WHERE origin=? AND request_key=?
                """, request.manual() ? "MANUAL" : "AFTER_SALE", request.outcomeKey());
        for (var row : rows) {
            if (!request.orderNo().equals(row.get("order_no")) || !request.userId().equals(row.get("user_id"))
                    || !Objects.equals(request.afterSaleId(), row.get("after_sale_id"))
                    || !Objects.equals(request.refundAttempt(), row.get("refund_attempt"))) {
                throw new IllegalStateException("Conflicting refund association");
            }
        }
        return !rows.isEmpty();
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void record(Payment payment, String key, String origin, OrderRefundedMessage event) {
        if (!active) return;
        String json = serializer.toJson(event);
        if ("SUCCESS".equals(event.getRefundStatus())) {
            // Payment is already locked. A replay may add an association but cannot replace the first fact.
            jdbc.update("""
                    INSERT INTO checkout_refund_evidence
                    (refund_no,payment_no,order_no,user_id,paid_amount,refund_amount,cumulative_amount,
                     refund_type,occurred_ms,original_message) VALUES (?,?,?,?,?,?,?,?,?,?)
                    ON DUPLICATE KEY UPDATE refund_no=refund_no
                    """, event.getRefundNo(), payment.getPaymentNo(), event.getOrderNo(), event.getUserId(),
                    payment.getAmount(), event.getRefundAmount(), event.getCumulativeRefundAmount(),
                    event.getRefundType(), event.getOccurredAt().atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(), json);
            var row = jdbc.queryForMap("""
                    SELECT * FROM checkout_refund_evidence WHERE refund_no=? FOR UPDATE
                    """, event.getRefundNo());
            if (!payment.getPaymentNo().equals(row.get("payment_no")) || !event.getOrderNo().equals(row.get("order_no"))
                    || !event.getUserId().equals(row.get("user_id"))
                    || !event.getRefundType().equals(row.get("refund_type"))
                    || payment.getAmount().compareTo((BigDecimal) row.get("paid_amount")) != 0
                    || event.getRefundAmount().compareTo((BigDecimal) row.get("refund_amount")) != 0
                    || event.getCumulativeRefundAmount().compareTo((BigDecimal) row.get("cumulative_amount")) != 0) {
                throw new IllegalStateException("Conflicting refund evidence");
            }
        }
        jdbc.update("""
                INSERT INTO checkout_refund_attempt
                (order_no,user_id,request_key,origin,after_sale_id,manual_refund_key,refund_attempt,
                 refund_status,refund_no,original_message) VALUES (?,?,?,?,?,?,?,?,?,?)
                ON DUPLICATE KEY UPDATE id=id
                """, event.getOrderNo(), event.getUserId(), key, origin, event.getAfterSaleId(),
                event.getManualRefundKey(), event.getRefundAttempt(), event.getRefundStatus(), event.getRefundNo(), json);
        var saved = jdbc.queryForMap("""
                SELECT * FROM checkout_refund_attempt WHERE origin=? AND request_key=? AND refund_status=? FOR UPDATE
                """, origin, key, event.getRefundStatus());
        if (!event.getOrderNo().equals(saved.get("order_no")) || !event.getUserId().equals(saved.get("user_id"))
                || !Objects.equals(event.getRefundNo(), saved.get("refund_no"))
                || !Objects.equals(event.getRefundAttempt(), saved.get("refund_attempt"))
                || !Objects.equals(event.getAfterSaleId(), saved.get("after_sale_id"))) {
            throw new IllegalStateException("Conflicting refund request");
        }
    }

    @Transactional
    public RefundPage page(String order, long cursor, int limit) {
        // Page by the latest association, so adding a link makes an old refund visible again.
        String sql = """
                SELECT page.id,e.*,link.request_key,link.after_sale_id,link.manual_refund_key,
                       link.refund_attempt,link.origin
                FROM (
                    SELECT a.id,a.refund_no FROM checkout_refund_attempt a
                    WHERE a.refund_status='SUCCESS' AND a.id>?
                    AND NOT EXISTS (SELECT 1 FROM checkout_refund_attempt b
                                    WHERE b.refund_no=a.refund_no AND b.id>a.id)
                    %s ORDER BY a.id LIMIT ?
                ) page
                JOIN checkout_refund_evidence e ON e.refund_no=page.refund_no
                JOIN checkout_refund_attempt link ON link.refund_no=page.refund_no
                ORDER BY page.id,link.id
                """.formatted(order == null ? "" : "AND a.order_no=?");
        Object[] args = order == null ? new Object[]{cursor, limit + 1} : new Object[]{cursor, order, limit + 1};
        return jdbc.query(sql, rs -> {
            var items = new ArrayList<RefundEvidence>();
            long lastId = cursor;
            boolean more = rs.next();
            while (more && items.size() < limit) {
                lastId = rs.getLong("id");
                String refundNo = rs.getString("refund_no");
                String paymentNo = rs.getString("payment_no");
                String orderNo = rs.getString("order_no");
                long userId = rs.getLong("user_id");
                var paid = rs.getBigDecimal("paid_amount");
                var amount = rs.getBigDecimal("refund_amount");
                var cumulative = rs.getBigDecimal("cumulative_amount");
                var type = RefundType.valueOf(rs.getString("refund_type"));
                var time = Instant.ofEpochMilli(rs.getLong("occurred_ms"));
                var message = rs.getString("original_message");
                var associations = new ArrayList<Association>();
                do {
                    int attempt = rs.getInt("refund_attempt");
                    associations.add(new Association(rs.getString("request_key"), rs.getObject("after_sale_id", Long.class),
                            rs.getString("manual_refund_key"), attempt == 0 ? null : attempt, rs.getString("origin")));
                    more = rs.next();
                } while (more && lastId == rs.getLong("id"));
                items.add(new RefundEvidence(paymentNo, refundNo, orderNo, userId, paid, amount, cumulative,
                        type, "SUCCESS", time, associations, message));
            }
            return new RefundPage(items, more ? Long.toString(lastId) : null);
        }, args);
    }
}

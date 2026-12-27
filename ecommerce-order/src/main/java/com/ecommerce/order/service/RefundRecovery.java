package com.ecommerce.order.service;

import com.ecommerce.common.checkout.CheckoutV2.*;
import com.ecommerce.order.client.CheckoutPeers;
import com.ecommerce.order.settlement.ActiveCheckout;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.SchedulingConfigurer;
import org.springframework.scheduling.config.ScheduledTaskRegistrar;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.*;

@Component
@ActiveCheckout
@RequiredArgsConstructor
@Slf4j
public class RefundRecovery implements SchedulingConfigurer {
    private final JdbcTemplate db;
    private final AfterSaleService sales;
    private final tools.jackson.databind.json.JsonMapper json;
    private final CheckoutPeers.Payment payments;

    @Value("${checkout.v2.tokens.order-payment-refund}")
    private String token;

    @Value("${checkout.v2.recovery:true}")
    private boolean enabled;

    private String last = "";

    private final org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler scheduler =
            new org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler();

    @jakarta.annotation.PreDestroy
    void shutdown() {
        scheduler.shutdown();
    }

    @Override
    public void configureTasks(ScheduledTaskRegistrar tasks) {
        if (!enabled) return;
        scheduler.setThreadNamePrefix(getClass().getSimpleName() + "-");
        scheduler.setPoolSize(2);
        scheduler.initialize();
        scheduler.scheduleWithFixedDelay(this::reversePage, Duration.ofSeconds(10));
        scheduler.scheduleWithFixedDelay(this::scan, Duration.ofSeconds(5));
    }

    public void scan() {
        var orders =
                db.queryForList(
                        "select order_no from checkout_outcome where order_no>? order by order_no"
                            + " limit 50",
                        String.class,
                        last);
        for (String no : orders) {
            try {
                reconcile(no);
            } catch (RuntimeException ex) {
                log.warn(
                        "Refund reconciliation pending order={} type={}",
                        no,
                        ex.getClass().getSimpleName());
            }
            last = no;
        }
        if (orders.size() < 50) last = "";
    }

    /** A page advances only after every unmatched success has a durable investigation record. */
    public void reversePage() {
        if (!com.ecommerce.common.checkout.CheckoutV2.authorized(token, token))
            throw new IllegalStateException();
        var state = db.queryForMap("select * from checkout_payment_scan where scan_id=1");
        String cursor = (String) state.get("cursor_value");
        var response = payments.refunds(token, null, cursor, 100);
        if (response.getCode() != 200) throw new IllegalStateException();
        var page = response.getData();
        if (cursor != null && cursor.equals(page.nextCursor())) throw new IllegalStateException();
        for (var e : page.items()) {
            var origins = db.queryForList("select origin from checkout_route where order_no=?",
                    String.class, e.orderNo());
            if (!origins.isEmpty() && !"V2".equals(origins.getFirst())) continue;
            String reason = "SOURCE_UNKNOWN";
            if (!origins.isEmpty()) {
                try {
                    reconcile(e.orderNo());
                    if (db.queryForObject("select count(*) from checkout_refund where refund_no=? and order_no=?",
                            Integer.class,e.refundNo(),e.orderNo()) != 1) throw new IllegalStateException();
                    sales.verifiedRefund(e);
                    db.update("delete from checkout_payment_gap where refund_no=? and order_no=?",
                            e.refundNo(), e.orderNo());
                    continue;
                } catch (RuntimeException pending) {
                    reason = "EVIDENCE_UNRESOLVED";
                }
            }
            db.update("insert into checkout_payment_gap(refund_no,order_no,reason) values(?,?,?) "
                    + "on duplicate key update reason=?", e.refundNo(), e.orderNo(), reason, reason);
        }
        db.update("update checkout_payment_scan set cursor_value=?,epoch=epoch+1 where scan_id=1 and epoch=?",
                page.nextCursor(),state.get("epoch"));
    }

    public void reconcile(String no) {
        if (!com.ecommerce.common.checkout.CheckoutV2.authorized(token, token))
            throw new IllegalStateException();
        String cursor = null;
        Set<String> seen = new HashSet<>();
        var successes = new HashMap<String, RefundEvidence>();
        do {
            if (!seen.add(cursor)) throw new IllegalStateException();
            var response = payments.refunds(token, no, cursor, 100);
            if (response.getCode() != 200) throw new IllegalStateException();
            var page = response.getData();
            for (var e : page.items()) {
                var old = successes.putIfAbsent(e.refundNo(), e);
                if (!no.equals(e.orderNo()) || old != null && !old.equals(e))
                    throw new IllegalStateException();
            }
            cursor = page.nextCursor();
        } while (cursor != null);
        successes.values().stream()
                .sorted(Comparator.comparing(RefundEvidence::cumulativeRefundAmount))
                .forEach(sales::verifiedRefund);
        Outcome current =
                json.readValue(
                        db.queryForObject(
                                "select payload from checkout_outcome where order_no=?",
                                String.class,
                                no),
                        Outcome.class);
        if (!com.ecommerce.common.checkout.CheckoutV2.reconciles(current, successes.values()))
            throw new IllegalStateException("Payment evidence set mismatch");
    }
}

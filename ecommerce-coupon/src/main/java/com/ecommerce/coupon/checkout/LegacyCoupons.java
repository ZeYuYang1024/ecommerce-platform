package com.ecommerce.coupon.checkout;

import com.ecommerce.common.checkout.CheckoutV2;
import com.ecommerce.common.checkout.CheckoutV2.*;
import com.ecommerce.common.result.Result;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.Objects;

import static com.ecommerce.coupon.checkout.CouponLedger.*;

@Slf4j
@Service
@EnableScheduling
@RequiredArgsConstructor
@ConditionalOnProperty(name="checkout.v2.enabled", havingValue="true")
public class LegacyCoupons {
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final CouponLedger ledger;
    private final OrderFacts order;
    private final Environment env;

    private String token(String operation) {
        check(!TransactionSynchronizationManager.isActualTransactionActive());
        String value = env.getProperty("checkout.v2.tokens.coupon-order-" + operation);
        check(CheckoutV2.authorized(value,value));
        return value;
    }

    private <T> T data(Result<T> result) {
        check(result != null && result.getCode() == 200 && result.getData() != null);
        return result.getData();
    }

    private Source source(String no, long id) {
        Source s = data(order.source(no,token("source")));
        check(no.equals(s.orderNo()) && Objects.equals(id,s.userCouponId()));
        return s;
    }

    static LegacyCommand command(Source s, String generation) {
        String resource = s.userCouponId().toString();
        String digest = CheckoutV2.hash(List.of("legacy-v1",s.orderNo(),Long.toString(s.userId()),
                generation,"COUPON",resource,resource));
        return new LegacyCommand(s.orderNo(),s.userId(),generation,Asset.COUPON,resource,digest);
    }

    private String lock(LegacyCommand c) {
        db.update("""
                INSERT INTO checkout_legacy_coupon(order_no,generation,user_id,resource_id,payload_hash,state)
                VALUES (?,?,?,?,?,'NEW') ON DUPLICATE KEY UPDATE order_no=order_no
                """,c.orderNo(),c.generation(),c.userId(),c.resourceId(),c.payloadHash());
        return db.queryForObject("SELECT * FROM checkout_legacy_coupon WHERE order_no=? FOR UPDATE",(rs,n) -> {
            check(c.generation().equals(rs.getString("generation")) && c.userId() == rs.getLong("user_id")
                    && c.resourceId().equals(rs.getString("resource_id")) && c.payloadHash().equals(rs.getString("payload_hash")));
            return rs.getString("state");
        },c.orderNo());
    }

    public void use(String no, long id, String generation) {
        Source s = source(no,id);
        LegacyCommand c = command(s,generation);
        check(s.matchesLegacy(c,Phase.LEGACY_READY));
        tx.executeWithoutResult(status -> {
            String state = lock(c);
            var b = ledger.binding(id,false);
            check(b != null && b.user() == c.userId());
            if (state.equals("HELD")) {
                b = ledger.binding(id,true);
                check(b != null && b.user() == c.userId() && b.status() == 1 && no.equals(b.order()));
                return;
            }
            check(state.equals("NEW"));
            ledger.hold(id,c.userId(),no,b.template(),null);
            one(db.update("UPDATE checkout_legacy_coupon SET state='HELD' WHERE order_no=?",no));
        });
    }

    public LegacyCommand seal(LegacyCommand c) {
        Source s = source(c.orderNo(),Long.parseLong(c.resourceId()));
        check(c.asset() == Asset.COUPON && c.equals(command(s,c.generation())) && s.matchesLegacy(c,Phase.FAILED));
        close(c,false);
        return c;
    }

    private void close(LegacyCommand c, boolean cancelled) {
        tx.executeWithoutResult(status -> {
            ledger.releaseGate();
            String state = lock(c);
            String target = cancelled ? "RELEASED" : "SEALED";
            if (state.equals(target)) return;
            check(state.equals("NEW") || state.equals("HELD"));
            long id = Long.parseLong(c.resourceId());
            var b = ledger.binding(id,true);
            if (state.equals("HELD") || (b != null && c.orderNo().equals(b.order()))) {
                ledger.release(id,c.userId(),c.orderNo());
            } else if (cancelled) {
                // Historical cancellations may have already freed the coupon.
                check(b != null && b.user() == c.userId() && !c.orderNo().equalsIgnoreCase(b.order()));
            }
            one(db.update("UPDATE checkout_legacy_coupon SET state=? WHERE order_no=?",target,c.orderNo()));
        });
    }

    public void enqueue(String no, long id) {
        check(no != null && !no.isBlank() && id > 0);
        db.update("""
                INSERT INTO checkout_coupon_inbox(order_no,resource_id) VALUES(?,?)
                ON DUPLICATE KEY UPDATE order_no=order_no
                """,no,id);
    }

    public void release(String no, long id, String generation) {
        Source s = source(no,id);
        if (s.origin() == Origin.V2 && generation == null) return; // only signed v2 outcomes may release
        boolean historical = s.origin() == Origin.HISTORICAL;
        check(historical || s.origin() == Origin.LEGACY);
        String expected = historical ? "HISTORICAL" : s.generation();
        check(generation == null || generation.equals(expected));
        LegacyCommand c = command(s,expected);
        if (!historical) check(s.matchesLegacy(c,s.phase()));
        if (s.phase() == Phase.FAILED) {
            close(c,false);
            return;
        }
        check(s.phase() == Phase.CREATED);
        // Original orders have a member snapshot but may predate checkout_outcome.
        var snapshot = data(order.snapshot(no));
        check(no.equals(snapshot.getOrderNo()) && Objects.equals(s.userId(),snapshot.getUserId()));
        if (Objects.equals(snapshot.getStatus(),com.ecommerce.common.constant.OrderStatus.CANCELLED)) {
            close(c,true);
            return;
        }
        // REFUNDED alone is insufficient. Require historical cancellation evidence.
        Outcome o = data(order.outcome(no,token("outcome")));
        check(o.orderNo().equals(no) && o.userId() == s.userId() && Objects.equals(id,o.userCouponId())
                && o.cancelledOnce() && o.releaseCoupon());
        close(c,true);
    }

    private record Pending(String no, long id) {}

    @Scheduled(fixedDelayString="${checkout.v2.coupon-retry-ms:5000}")
    public void retry() {
        var due = db.query("""
                SELECT order_no,resource_id FROM checkout_coupon_inbox
                WHERE state='PENDING' AND next_try<=NOW(6) ORDER BY next_try LIMIT 50
                """,(rs,n) -> new Pending(rs.getString(1),rs.getLong(2)));
        for (Pending p : due) {
            if (db.update("""
                    UPDATE checkout_coupon_inbox SET attempts=attempts+1,next_try=NOW(6)+INTERVAL 30 SECOND
                    WHERE order_no=? AND resource_id=? AND state='PENDING' AND next_try<=NOW(6)
                    """,p.no,p.id) != 1) continue;
            try {
                release(p.no,p.id,null);
                db.update("UPDATE checkout_coupon_inbox SET state='DONE' WHERE order_no=? AND resource_id=?",p.no,p.id);
            } catch (RuntimeException ex) {
                log.warn("Coupon release pending order={} error={}",p.no,ex.getClass().getSimpleName());
            }
        }
    }
}

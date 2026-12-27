package com.ecommerce.coupon.checkout;

import com.ecommerce.common.checkout.CheckoutV2.*;
import com.ecommerce.common.result.BusinessException;
import com.ecommerce.coupon.common.CouponErrorCode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.*;

import static com.ecommerce.coupon.common.CouponErrorCode.*;

@Component
@ConditionalOnProperty(name="checkout.v2.enabled", havingValue="true")
class CouponLedger {
    private final JdbcTemplate db;
    private final ZoneId zone;

    CouponLedger(JdbcTemplate db, @Value("${checkout.v2.coupon-zone:Asia/Shanghai}") String zone) {
        this.db = db;
        this.zone = ZoneId.of(zone);
        db.update("UPDATE checkout_coupon_gate SET guarded=true WHERE id=1 AND guarded=false");
        check(Boolean.TRUE.equals(db.queryForObject("SELECT guarded FROM checkout_coupon_gate WHERE id=1", Boolean.class)));
    }


    static void check(boolean condition) {
        if (!condition) throw new ResponseStatusException(HttpStatus.CONFLICT);
    }

    static void one(int rows) { check(rows == 1); }

    void releaseGate() {
        check(Boolean.TRUE.equals(db.queryForObject(
                "SELECT release_enabled FROM checkout_coupon_gate WHERE id=1 FOR SHARE", Boolean.class)));
    }

    Instant instant(LocalDateTime local) {
        return local == null ? null : local.atZone(zone).toInstant();
    }

    private Instant now() {
        return db.queryForObject("SELECT UTC_TIMESTAMP()", LocalDateTime.class).toInstant(ZoneOffset.UTC);
    }

    record Binding(long user, long template, int status, String order, LocalDateTime used) {}

    Binding binding(long id, boolean lock) {
        return db.query("SELECT user_id,template_id,status,order_no,used_at FROM user_coupon WHERE id=? AND deleted=0"
                + (lock ? " FOR UPDATE" : ""), (rs,n) -> new Binding(rs.getLong(1), rs.getLong(2),
                rs.getObject(3,Integer.class), rs.getString(4), rs.getObject(5,LocalDateTime.class)), id)
                .stream().findFirst().orElse(null);
    }

    private CouponRule rule(long id, boolean lock) {
        return db.query("""
                SELECT merchant_id,type,min_amount,discount_amount,discount_rate,start_time,end_time,status
                FROM coupon_template WHERE id=? AND deleted=0
                """ + (lock ? " FOR UPDATE" : ""), (rs,n) -> new CouponRule(id,rs.getObject(1,Long.class),
                rs.getString(2),rs.getBigDecimal(3),rs.getBigDecimal(4),rs.getBigDecimal(5),
                instant(rs.getObject(6,LocalDateTime.class)),instant(rs.getObject(7,LocalDateTime.class)),
                rs.getInt(8)),id).stream().findFirst().orElse(null);
    }

    private static void require(boolean condition, CouponErrorCode code) {
        if (!condition) throw new BusinessException(code);
    }

    private static void available(Binding b, long user, long template, CouponRule rule, Instant now) {
        require(b != null && b.user == user && b.template == template, COUPON_NOT_AVAILABLE);
        require(b.status == 0 && b.order == null && b.used == null, COUPON_ALREADY_USED);
        require(rule != null && rule.status() == 1 && (rule.startTime() == null || !rule.startTime().isAfter(now)),
                COUPON_NOT_AVAILABLE);
        require(rule.endTime() == null || now.isBefore(rule.endTime()), COUPON_EXPIRED);
    }

    Quote quote(QuoteRequest request) {
        Binding b = binding(request.userCouponId(),false);
        require(b != null, COUPON_NOT_AVAILABLE);
        return price(request,b,b.template,rule(b.template,false),now());
    }

    private Quote price(QuoteRequest request, Binding b, long template, CouponRule rule, Instant now) {
        available(b, request.userId(),template,rule,now);
        BigDecimal amount = rule.merchantId() == null ? request.originalTotal()
                : request.merchantSubtotals().get(rule.merchantId());
        require(amount != null, COUPON_MERCHANT_NOT_IN_ORDER);
        require(rule.minAmount() == null || amount.compareTo(rule.minAmount()) >= 0, MIN_AMOUNT_NOT_MET);
        BigDecimal discount = switch (rule.type()) {
            case "FLAT", "FULL_REDUCTION" -> {
                require(rule.discountAmount() != null && rule.discountAmount().signum() > 0, INVALID_TEMPLATE);
                yield rule.discountAmount();
            }
            case "DISCOUNT" -> {
                BigDecimal rate = rule.discountRate();
                require(rate != null && rate.signum() > 0 && rate.compareTo(BigDecimal.ONE) <= 0, INVALID_TEMPLATE);
                yield amount.multiply(BigDecimal.ONE.subtract(rate)).setScale(2,RoundingMode.HALF_UP);
            }
            default -> throw new BusinessException(INVALID_TEMPLATE);
        };
        return new Quote(request,template,rule.ruleHash(),discount.min(amount),
                rule.endTime() == null ? Instant.parse("9999-12-31T23:59:59Z") : rule.endTime());
    }

    LocalDateTime hold(long id, long user, String order, long template, Quote expected) {
        CouponRule rule = rule(template,true);
        Binding b = binding(id,true);
        Instant now = now();
        if (expected == null) available(b,user,template,rule,now);
        else {
            require(expected.equals(price(expected.request(),b,template,rule,now)), COUPON_NOT_AVAILABLE);
            require(expected.discount().compareTo(expected.request().originalTotal()) < 0, COUPON_NOT_AVAILABLE);
        }
        LocalDateTime used = LocalDateTime.ofInstant(now,zone);
        one(db.update("""
                UPDATE user_coupon SET status=1,order_no=?,used_at=?
                WHERE id=? AND user_id=? AND template_id=? AND deleted=0 AND status=0 AND order_no IS NULL
                """,order,used,id,user,template));
        return used;
    }

    void release(long id, long user, String order) {
        one(db.update("""
                UPDATE user_coupon SET status=0,order_no=NULL,used_at=NULL
                WHERE id=? AND user_id=? AND deleted=0 AND status=1 AND BINARY order_no=BINARY ?
                """,id,user,order));
    }
}

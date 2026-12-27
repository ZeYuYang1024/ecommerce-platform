package com.ecommerce.order.checkout;

import static com.ecommerce.common.checkout.CheckoutV2.*;

import com.ecommerce.common.checkout.CheckoutV2.*;
import com.ecommerce.order.dto.request.CreateOrderRequest;
import com.ecommerce.order.entity.Order;
import com.ecommerce.order.settlement.ActiveCheckout;

import feign.RequestInterceptor;
import feign.RequestTemplate;

import lombok.RequiredArgsConstructor;

import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.*;
import java.util.concurrent.Semaphore;
import java.util.function.Supplier;

@Component
@ActiveCheckout
@RequiredArgsConstructor
class LegacyScope implements RequestInterceptor {
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final Environment env;
    private final com.zaxxer.hikari.HikariDataSource markerPool =
            new com.zaxxer.hikari.HikariDataSource();

    @jakarta.annotation.PostConstruct
    void init() {
        markerPool.setJdbcUrl(env.getRequiredProperty("spring.datasource.url"));
        markerPool.setUsername(env.getRequiredProperty("spring.datasource.username"));
        markerPool.setPassword(env.getRequiredProperty("spring.datasource.password"));
        markerPool.setMaximumPoolSize(2);
        markerPool.setConnectionTimeout(1000);
    }

    @jakarta.annotation.PreDestroy
    void close() {
        markerPool.close();
    }

    private final Semaphore permits = new Semaphore(4);
    private static final ThreadLocal<Source> ACTIVE = new ThreadLocal<>();

    static Source current() {
        return ACTIVE.get();
    }

    static void check(boolean ok) {
        if (!ok) throw new UnknownCheckout();
    }

    static String uuid() {
        return UUID.randomUUID().toString();
    }

    static String number(long buyer, String key) {
        return key == null
                ? OrderCheckoutImpl.generateOrderNo()
                : "C"
                        + OrderCheckoutImpl.digest(buyer + ":" + key)
                                .substring(0, 31)
                                .toUpperCase(Locale.ROOT);
    }

    static int points(CreateOrderRequest r) {
        return Boolean.TRUE.equals(r.getUsePoints())
                ? Math.max(0, Objects.requireNonNullElse(r.getPointsToUse(), 0))
                : 0;
    }

    static LegacyCommand command(Source s, Asset a) {
        String resource =
                a == Asset.POINTS ? String.valueOf(s.userId()) : String.valueOf(s.userCouponId());
        return new LegacyCommand(
                s.orderNo(), s.userId(), s.generation(), a, resource, s.assetHashes().get(a));
    }

    public void apply(RequestTemplate t) {
        Source s = current();
        if (s == null) return;
        String peer =
                switch (t.path()) {
                    case "/api/v1/internal/member/points/reservations" -> "member";
                    case "/api/v1/internal/coupons/use" -> "coupon";
                    default -> null;
                };
        if (peer != null) {
            new JdbcTemplate(markerPool)
                    .update(
                            """
                                                        insert into checkout_legacy_send(generation,order_no) values(?,?)
                                                        on duplicate key update generation=checkout_legacy_send.generation
                                                        """,
                            s.generation(),
                            s.orderNo());
            t.header(TOKEN, token(peer, "legacy"));
            t.header("X-Checkout-Generation", s.generation());
        }
    }

    String token(String peer, String op) {
        String key = env.getRequiredProperty("checkout.v2.tokens.order-" + peer + "-" + op);
        check(authorized(key, key));
        return key;
    }

    void seckill(Order o) {
        db.update(
                """
                insert into checkout_route(order_no,user_id,client_request_id,fingerprint,origin,phase)
                values(?,?,?,?,'SECKILL','CREATED')
                """,
                o.getOrderNo(),
                o.getUserId(),
                o.getClientRequestId(),
                o.getCheckoutFingerprint());
    }

    <T> T run(long buyer, CreateOrderRequest r, String fp, Supplier<T> call) {
        check(permits.tryAcquire());
        try {
            String no = number(buyer, r.getClientRequestId()), gen = uuid();
            int count = points(r);
            Long coupon = r.getUserCouponId();
            var prefix = List.of("legacy-v1", no, String.valueOf(buyer), gen);
            String ph = count == 0 ? null : digest(prefix, "POINTS", buyer, count);
            String ch = coupon == null ? null : digest(prefix, "COUPON", coupon, coupon);
            tx.executeWithoutResult(
                    x -> {
                        db.update(
                                """
                                insert into checkout_route(order_no,user_id,client_request_id,fingerprint,origin,phase,generation,
                                    points,user_coupon_id,points_hash,coupon_hash,expires)
                                values(?,?,?,?,'LEGACY','LEGACY_READY',?,?,?,?,?,now(6)+interval 2 minute)
                                on duplicate key update order_no=checkout_route.order_no
                                """,
                                no,
                                buyer,
                                r.getClientRequestId(),
                                fp,
                                gen,
                                count,
                                coupon,
                                ph,
                                ch);
                        var prior =
                                db.queryForMap(
                                        "select * from checkout_route where order_no=? for update",
                                        no);
                        check(
                                Objects.equals(
                                                prior.get("client_request_id"),
                                                r.getClientRequestId())
                                        && (Long) prior.get("user_id") == buyer
                                        && "LEGACY".equals(prior.get("origin")));
                        if (!gen.equals(prior.get("generation"))
                                && !"CREATED".equals(prior.get("phase"))) {
                            check(r.getClientRequestId() != null);
                            if (!db.queryForList(
                                            "select generation from checkout_legacy_send where"
                                                + " generation=? for update",
                                            prior.get("generation"))
                                    .isEmpty())
                                throw new com.ecommerce.common.result.BusinessException(
                                        com.ecommerce.order.common.OrderErrorCode.ORDER_FORBIDDEN);
                            db.update(
                                    """
                                    update checkout_route set generation=?,phase='LEGACY_READY',points=?,user_coupon_id=?,
                                    points_hash=?,coupon_hash=?,fingerprint=?,expires=now(6)+interval 2 minute where order_no=?
                                    """,
                                    gen,
                                    count,
                                    coupon,
                                    ph,
                                    ch,
                                    fp,
                                    no);
                        }
                        if (!"CREATED".equals(prior.get("phase")))
                            check(
                                    db.queryForList(
                                                    "select id from `order` where order_no=? or"
                                                        + " (user_id=? and client_request_id=?) for"
                                                        + " update",
                                                    no,
                                                    buyer,
                                                    r.getClientRequestId())
                                            .isEmpty());
                    });
            return tx.execute(
                    x -> {
                        var row =
                                db.queryForMap(
                                        "select * from checkout_route where order_no=? for update",
                                        no);
                        check(
                                "LEGACY".equals(row.get("origin"))
                                        && buyer == ((Number) row.get("user_id")).longValue());
                        if (!fp.equals(row.get("fingerprint"))) throw RoutedCheckout.conflict();
                        if ("CREATED".equals(row.get("phase")))
                            return RoutedCheckout.replay(call, no, db);
                        check(
                                "LEGACY_READY".equals(row.get("phase"))
                                        && gen.equals(row.get("generation")));
                        ACTIVE.set(source(row));
                        try {
                            T value = call.get();
                            check(
                                    db.update(
                                                    "update checkout_route set phase='CREATED'"
                                                        + " where order_no=? and"
                                                        + " phase='LEGACY_READY'",
                                                    no)
                                            == 1);
                            return value;
                        } finally {
                            ACTIVE.remove();
                        }
                    });
        } finally {
            permits.release();
        }
    }

    private String digest(List<String> prefix, String asset, long resource, long quantity) {
        var fields = new ArrayList<>(prefix);
        fields.addAll(List.of(asset, String.valueOf(resource), String.valueOf(quantity)));
        return hash(fields);
    }

    static Source source(Map<String, Object> row) {
        var hashes = new EnumMap<Asset, String>(Asset.class);
        for (var asset : Asset.values()) {
            String h = (String) row.get(asset == Asset.POINTS ? "points_hash" : "coupon_hash");
            if (h != null) hashes.put(asset, h);
        }
        String d = (String) row.get("decision");
        return new Source(
                (String) row.get("order_no"),
                (Long) row.get("user_id"),
                Origin.valueOf((String) row.get("origin")),
                Phase.valueOf((String) row.get("phase")),
                (String) row.get("generation"),
                (String) row.get("intent_id"),
                d == null ? null : Decision.valueOf(d),
                (Long) row.get("version"),
                hashes,
                (Long) row.get("user_coupon_id"),
                (Integer) row.get("points"));
    }
}

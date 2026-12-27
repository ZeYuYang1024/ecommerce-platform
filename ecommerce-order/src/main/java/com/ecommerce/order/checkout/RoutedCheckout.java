package com.ecommerce.order.checkout;

import static com.ecommerce.order.checkout.LegacyScope.*;
import static com.ecommerce.order.checkout.OrderCheckoutImpl.checkoutFingerprint;

import com.ecommerce.common.checkout.CheckoutV2.*;
import com.ecommerce.common.dto.CheckoutCartLine;
import com.ecommerce.common.result.*;
import com.ecommerce.order.common.OrderErrorCode;
import com.ecommerce.order.dto.request.CreateOrderRequest;
import com.ecommerce.order.dto.response.OrderVO;
import com.ecommerce.order.mapper.*;
import com.ecommerce.order.query.view.OrderViews;
import com.ecommerce.order.settlement.ActiveCheckout;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.request.*;

import java.sql.Timestamp;
import java.util.*;
import java.util.function.Supplier;

@Service
@Primary
@ActiveCheckout
@Transactional(propagation = Propagation.NEVER)
public class RoutedCheckout implements OrderCheckout {
    private final OrderCheckout old;
    private final LegacyScope legacy;
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final Quotes quotes;
    private final CheckoutDriver driver;
    private final OrderViews views;
    private final OrderMapper orders;
    private final OrderItemMapper items;

    public RoutedCheckout(
            @Qualifier("orderCheckoutImpl") OrderCheckout old,
            LegacyScope legacy,
            JdbcTemplate db,
            TransactionTemplate tx,
            Quotes quotes,
            CheckoutDriver driver,
            OrderViews views,
            OrderMapper orders,
            OrderItemMapper items) {
        this.old = old;
        this.legacy = legacy;
        this.db = db;
        this.tx = tx;
        this.quotes = quotes;
        this.driver = driver;
        this.views = views;
        this.orders = orders;
        this.items = items;
    }

    public record Attempt(
            String clientRequestId, String state, String orderNo, String reasonCode) {}

    static final String READ =
            """
            select r.*,i.decision,i.version,i.reason_code,i.order_id from checkout_route r
            left join checkout_intent i on i.intent_id=r.intent_id and i.order_no=r.order_no
            """;

    static BusinessException conflict() {
        return new BusinessException(OrderErrorCode.CHECKOUT_CONFLICT);
    }

    static <T> T replay(Supplier<T> call, String no, JdbcTemplate db) {
        check(
                db.queryForObject(
                                "select count(*) from `order` where order_no=? and deleted=0",
                                Integer.class,
                                no)
                        == 1);
        return call.get();
    }

    private Map<String, Object> find(long user, String key) {
        if (key == null) return null;
        var rows =
                db.queryForList(READ + " where r.user_id=? and r.client_request_id=?", user, key);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private Attempt view(Map<String, Object> row) {
        if (row == null) throw new BusinessException(OrderErrorCode.ORDER_NOT_FOUND);
        Source s = source(row);
        if (s.origin() != Origin.V2) throw new BusinessException(OrderErrorCode.ORDER_NOT_FOUND);
        if (s.decision() == Decision.COMMIT)
            check(
                    db.queryForObject(
                                    """
select count(*) from `order` where id=? and order_no=? and user_id=? and deleted=0
""",
                                    Integer.class,
                                    row.get("order_id"),
                                    s.orderNo(),
                                    s.userId())
                            == 1);
        return new Attempt(
                (String) row.get("client_request_id"),
                s.decision() == null ? "REGISTERED" : s.decision().name(),
                s.decision() == Decision.COMMIT ? s.orderNo() : null,
                (String) row.get("reason_code"));
    }

    public Attempt issue(long user, String nonce, CreateOrderRequest r) {
        String fp = checkoutFingerprint(r);
        check(user > 0);
        if (r.getUserCouponId() != null && r.getUserCouponId() <= 0)
            throw new BusinessException(OrderErrorCode.ORDER_FORBIDDEN);
        var previous = db.queryForList(READ + " where r.user_id=? and issue_nonce=?", user, nonce);
        if (previous.isEmpty()) {
            String key = "v2_" + uuid().replace("-", "");
            int bucket = (int) (user % 100);
            try {
                tx.executeWithoutResult(
                        x -> {
                            long gen =
                                    db.queryForObject(
                                            "select generation from checkout_gate where bucket_id=?"
                                                    + " and enabled=1 for share",
                                            Long.class,
                                            bucket);
                            check(
                                    db.queryForObject(
                                                    "select count(*) from `order` where order_no=?"
                                                        + " or (user_id=? and client_request_id=?)",
                                                    Integer.class,
                                                    number(user, key),
                                                    user,
                                                    key)
                                            == 0);
                            String intentId = uuid();
                            new Source(
                                    number(user, key),
                                    user,
                                    Origin.V2,
                                    Phase.REGISTERED,
                                    String.valueOf(gen),
                                    intentId,
                                    null,
                                    null,
                                    Map.of(),
                                    r.getUserCouponId(),
                                    points(r));
                            db.update(
                                    """
insert into checkout_route(order_no,user_id,client_request_id,issue_nonce,fingerprint,origin,phase,
    intent_id,bucket_id,generation,points,user_coupon_id,expires)
values(?,?,?,?,?,'V2','REGISTERED',?,?,?,?,?,now(6)+interval 15 minute)
""",
                                    number(user, key),
                                    user,
                                    key,
                                    nonce,
                                    fp,
                                    intentId,
                                    bucket,
                                    String.valueOf(gen),
                                    points(r),
                                    r.getUserCouponId());
                        });
            } catch (RuntimeException unknown) {
                /* resolve by nonce below */
            }
            previous = db.queryForList(READ + " where r.user_id=? and issue_nonce=?", user, nonce);
        }
        check(previous.size() == 1);
        if (!fp.equals(previous.getFirst().get("fingerprint"))) throw conflict();
        return view(previous.getFirst());
    }

    public Attempt attempt(long user, String key, boolean close) {
        var row = find(user, key);
        if (close && row != null && "REGISTERED".equals(row.get("phase"))) {
            if (row.get("user_coupon_id") instanceof Long coupon && coupon <= 0)
                repairInvalidRegistration(row);
            else accept(row, null, "CLOSED");
            row = find(user, key);
        }
        return view(row);
    }

    // No participant can be called before T1 commits the intent, hashes and DRIVE together.
    private void repairInvalidRegistration(Map<String, Object> row) {
        tx.executeWithoutResult(
                t -> {
                    Object id = row.get("intent_id"), no = row.get("order_no");
                    var locked =
                            db.queryForMap(
                                    "select * from checkout_route where intent_id=? for update",
                                    id);
                    if (!"REGISTERED".equals(locked.get("phase"))) return;
                    check(
                            "V2".equals(locked.get("origin"))
                                    && no.equals(locked.get("order_no"))
                                    && Objects.equals(row.get("user_id"), locked.get("user_id"))
                                    && locked.get("user_coupon_id") instanceof Long coupon
                                    && coupon <= 0
                                    && locked.get("points_hash") == null
                                    && locked.get("coupon_hash") == null);
                    check(
                            db.queryForList(
                                            "select id from `order` where order_no=? or (user_id=?"
                                                + " and client_request_id=?) for update",
                                            no,
                                            row.get("user_id"),
                                            row.get("client_request_id"))
                                    .isEmpty());
                    check(
                            db.queryForList(
                                            "select intent_id from checkout_intent where"
                                                + " intent_id=? or order_no=? for update",
                                            id,
                                            no)
                                    .isEmpty());
                    check(
                            db.queryForList(
                                            "select kind from checkout_work where intent_id=? for"
                                                + " update",
                                            id)
                                    .isEmpty());
                    check(
                            db.update(
                                            "update checkout_route set"
                                                + " phase='CLOSED',user_coupon_id=null where"
                                                + " intent_id=? and phase='REGISTERED'",
                                            id)
                                    == 1);
                    db.update(
                            """
insert into checkout_intent(intent_id,order_no,decision,reason_code,decided_at)
values(?,?,'ABORT','INVALID_COUPON',now(6))
""",
                            id,
                            no);
                });
    }

    private void accept(Map<String, Object> row, CheckoutSnapshot snap, String reason) {
        Source s = source(row);
        var sealed = snap == null ? null : quotes.seal(s.intentId(), snap);
        tx.executeWithoutResult(
                x -> {
                    boolean allowed = driver.gate(row);
                    var locked =
                            db.queryForMap(
                                    "select * from checkout_route where intent_id=? for update",
                                    s.intentId());
                    if (!"REGISTERED".equals(locked.get("phase"))) return;
                    check(
                            source(locked).equals(s)
                                    && Objects.equals(
                                            row.get("fingerprint"), locked.get("fingerprint")));
                    var now = db.queryForObject("select now(6)", Timestamp.class);
                    boolean expired =
                            db.queryForObject(
                                    "select expires<=now(6) from checkout_route where intent_id=?",
                                    Boolean.class,
                                    s.intentId());
                    if (!allowed
                            || expired
                            || snap == null
                            || !snap.deadline().isAfter(now.toInstant())) {
                        db.update(
                                "update checkout_route set phase='CLOSED' where intent_id=?",
                                s.intentId());
                        db.update(
                                """
insert into checkout_intent(intent_id,order_no,decision,reason_code,decided_at)
values(?,?,'ABORT',?,now(6))
""",
                                s.intentId(),
                                s.orderNo(),
                                !allowed
                                        ? "STOPPED"
                                        : expired || reason == null ? "EXPIRED" : reason);
                        return;
                    }
                    db.update(
                            "update checkout_route set phase='ACCEPTED',points_hash=?,coupon_hash=?"
                                    + " where intent_id=?",
                            snap.points() == null ? null : snap.points().identity().payloadHash(),
                            snap.coupon() == null ? null : snap.coupon().identity().payloadHash(),
                            s.intentId());
                    db.update(
                            """
insert into checkout_intent(intent_id,order_no,order_id,decision,snapshot,snapshot_hash,required_mask,deadline)
values(?,?,?,'OPEN',?,?,?,?)
""",
                            s.intentId(),
                            s.orderNo(),
                            snap.order().getId(),
                            sealed.bytes(),
                            sealed.hash(),
                            snap.mask(),
                            Timestamp.from(snap.deadline()));
                    db.update(
                            "insert into checkout_work(intent_id,kind) values(?,'DRIVE')",
                            s.intentId());
                });
    }

    @Override
    public OrderVO place(Long user, CreateOrderRequest request) {
        String key = request.getClientRequestId();
        String fp = checkoutFingerprint(request);
        var row = find(user, key);
        if (row == null || !"V2".equals(row.get("origin"))) {
            if (key != null
                    && db.queryForObject(
                                    "select count(*) from `order` where user_id=? and"
                                            + " client_request_id=? and deleted=0",
                                    Integer.class,
                                    user,
                                    key)
                            > 0) return old.place(user, request);
            check(key == null || !key.startsWith("v2_"));
            check(row == null || "LEGACY".equals(row.get("origin")));
            return legacy.run(user, request, fp, () -> old.place(user, request));
        }
        if (!fp.equals(row.get("fingerprint"))) throw conflict();
        boolean created = false;
        try {
            if ("REGISTERED".equals(row.get("phase"))) {
                check(
                        RequestContextHolder.getRequestAttributes()
                                        instanceof ServletRequestAttributes attr
                                && "2".equals(attr.getRequest().getHeader("X-Checkout-Version")));
                try {
                    var now = db.queryForObject("select now(6)", Timestamp.class).toInstant();
                    accept(row, quotes.quote(source(row), request, fp, now), null);
                } catch (Quotes.Rejected rejection) {
                    accept(row, null, rejection.getMessage());
                }
                created = driver.drive((String) row.get("intent_id"));
            }
        } catch (RuntimeException unknown) {
            /* never infer abort from a lost response */
        }
        row = find(user, key);
        Attempt a = view(row);
        if ("ABORT".equals(a.state())) throw new BusinessException(OrderErrorCode.ORDER_FORBIDDEN);
        check("COMMIT".equals(a.state()));
        var order = orders.selectById((Long) row.get("order_id"));
        check(order != null && fp.equals(order.getCheckoutFingerprint()));
        return created
                ? views.created(order)
                : views.replayed(order, items.findByOrderIds(List.of(order.getId())));
    }

    @Override
    public OrderVO recover(Long user, String key) {
        var row = find(user, key);
        if (row != null && "V2".equals(row.get("origin"))) {
            String state = view(row).state();
            if (state.equals("ABORT")) throw new BusinessException(OrderErrorCode.ORDER_NOT_FOUND);
            check(state.equals("COMMIT"));
        }
        return old.recover(user, key);
    }

    @Override
    public Result<Void> cleanPurchasedCart(Long user, String no, List<CheckoutCartLine> lines) {
        return old.cleanPurchasedCart(user, no, lines);
    }
}

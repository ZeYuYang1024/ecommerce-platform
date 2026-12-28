package com.ecommerce.order.checkout;

import static com.ecommerce.order.checkout.LegacyScope.*;
import static com.ecommerce.order.checkout.Quotes.data;

import com.ecommerce.common.checkout.CheckoutV2.*;
import com.ecommerce.common.dto.*;
import com.ecommerce.common.outbox.OutboxService;
import com.ecommerce.common.util.SnowflakeUtils;
import com.ecommerce.order.client.CheckoutPeers;
import com.ecommerce.order.mapper.*;
import com.ecommerce.order.settlement.*;

import lombok.RequiredArgsConstructor;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.TransactionTemplate;

import tools.jackson.databind.json.JsonMapper;

import java.time.LocalDateTime;
import java.util.*;

@lombok.extern.slf4j.Slf4j
@Service
@ActiveCheckout
@RequiredArgsConstructor
class CheckoutDriver {
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final Quotes quotes;
    private final CheckoutPeers.Member member;
    private final CheckoutPeers.Coupon coupon;
    private final LegacyScope config;
    private final OrderMapper orders;
    private final OrderItemMapper items;
    private final CheckoutLedger ledger;
    private final OutboxService outbox;
    private final JsonMapper json;

    boolean gate(Map<String, Object> row) {
        int bucket = (Integer) row.get("bucket_id");
        check(bucket == (Long) row.get("user_id") % 100);
        return db.queryForObject(
                "select enabled and generation=? from checkout_gate where bucket_id=? for share",
                Boolean.class,
                row.get("generation"),
                bucket);
    }

    private Map<String, Object> route(String id) {
        return db.queryForMap(RoutedCheckout.READ + " where r.intent_id=?", id);
    }

    record Lease(String id, String kind, String owner, long epoch) {}

    private Lease claim(String id, String kind) {
        return tx.execute(
                t -> {
                    if (kind.equals("DRIVE")) {
                        var row = route(id);
                        if (source(row).decision() != Decision.OPEN || !gate(row)) return null;
                    }
                    String owner = uuid();
                    if (db.update(
                                    """
update checkout_work set state='RUNNING',lease_until=now(6)+interval 15 second,
    owner=?,epoch=epoch+1,attempts=attempts+1 where intent_id=? and kind=?
and ((state='READY' and next_at<=now(6)) or (state='RUNNING' and lease_until<=now(6)))
""",
                                    owner,
                                    id,
                                    kind)
                            == 0) return null;
                    return new Lease(
                            id,
                            kind,
                            owner,
                            db.queryForObject(
                                    "select epoch from checkout_work where intent_id=? and kind=?",
                                    Long.class,
                                    id,
                                    kind));
                });
    }

    private void fence(Lease lease) {
        check(
                db.queryForObject(
                        """
                        select state='RUNNING' and owner=? and epoch=? and lease_until>now(6)
                        from checkout_work where intent_id=? and kind=? for update
                        """,
                        Boolean.class,
                        lease.owner(),
                        lease.epoch(),
                        lease.id(),
                        lease.kind()));
    }

    private Map<String, Object> lock(String id) {
        return db.queryForMap("select * from checkout_intent where intent_id=? for update", id);
    }

    private void verifyOpen(Map<String, Object> intent, Lease lease, long version) {
        check("OPEN".equals(intent.get("decision")) && (Long) intent.get("version") == version);
        fence(lease);
    }

    private CheckoutSnapshot snapshot(String id) {
        var row =
                db.queryForMap(
                        "select snapshot,snapshot_hash,order_id,order_no,required_mask from"
                                + " checkout_intent where intent_id=?",
                        id);
        var snap = quotes.open(id, (byte[]) row.get("snapshot"), (String) row.get("snapshot_hash"));
        check(
                snap.order().getId().equals(row.get("order_id"))
                        && snap.order().getOrderNo().equals(row.get("order_no"))
                        && snap.mask() == (Integer) row.get("required_mask"));
        return snap;
    }

    private CheckoutPeers peer(Asset a) {
        return a == Asset.POINTS ? member : coupon;
    }

    private String token(Asset a, String op) {
        return config.token(a == Asset.POINTS ? "member" : "coupon", op);
    }

    @Transactional(propagation = Propagation.NEVER)
    public boolean drive(String id) {
        Lease lease = claim(id, "DRIVE");
        if (lease == null) return false;
        try {
            return prepareAndCommit(id, lease);
        } catch (RuntimeException ex) {
            retry(lease, ex);
            throw ex;
        }
    }

    private void retry(Lease lease, RuntimeException failure) {
        log.warn(
                "Checkout pending intent={} kind={} epoch={} type={}",
                lease.id(),
                lease.kind(),
                lease.epoch(),
                failure.getClass().getSimpleName());
        db.update(
                """
update checkout_work set state='READY',
next_at=timestampadd(second,least(300,pow(2,least(attempts,9))+floor(rand()*3)),now(6))
where intent_id=? and kind=? and owner=? and epoch=? and state='RUNNING' and lease_until>now(6)
""",
                lease.id(),
                lease.kind(),
                lease.owner(),
                lease.epoch());
    }

    private boolean prepareAndCommit(String id, Lease lease) {
        var snap = snapshot(id);
        for (Asset a : Asset.values()) {
            Prepare sent = snap.branch(a);
            if (sent == null) continue;
            var before =
                    db.queryForMap(
                            "select version,prepared_mask,deadline>now(6) live from checkout_intent"
                                    + " where intent_id=?",
                            id);
            int bit = a == Asset.POINTS ? 1 : 2;
            if (((Integer) before.get("prepared_mask") & bit) != 0) continue;
            if (((Number) before.get("live")).intValue() == 0) {
                expire(id);
                return false;
            }
            Receipt ack =
                    data(peer(a).prepare(token(a, "prepare"), sent.identity().branchKey(), sent));
            check(ack.identity().equals(sent.identity()));
            boolean rejected = ack.state() == State.REJECTED;
            if (!rejected) check("OK".equals(ack.code()) && ack.confirms(sent));
            else
                check(
                        Set.of(
                                        "POINTS_INSUFFICIENT",
                                        "INVALID_SCENE",
                                        "COUPON_UNAVAILABLE",
                                        "COUPON_CHANGED",
                                        "COUPON_NOT_AVAILABLE",
                                        "RULE_CHANGED",
                                        "COUPON_REJECTED",
                                        "70010004",
                                        "70010005",
                                        "70010006",
                                        "70010007",
                                        "70010008",
                                        "70010011")
                                .contains(ack.code()));
            tx.executeWithoutResult(
                    t -> {
                        var intent = lock(id);
                        verifyOpen(intent, lease, (Long) before.get("version"));
                        if (rejected) {
                            abort(intent, "REJECTED_" + a, lease);
                            return;
                        }
                        check(
                                db.update(
                                                """
update checkout_intent set prepared_mask=prepared_mask|?,version=version+1,
reservation_no=coalesce(?,reservation_no),coupon_receipt=coalesce(?,coupon_receipt)
where intent_id=? and decision='OPEN' and version=?
""",
                                                bit,
                                                bit == 1 ? ack.receiptNo() : null,
                                                bit == 2 ? ack.receiptNo() : null,
                                                id,
                                                before.get("version"))
                                        == 1);
                        fence(lease);
                    });
            if (rejected) return false;
        }
        return tx.execute(
                t -> {
                    var row = route(id);
                    boolean allowed = gate(row);
                    var intent = lock(id);
                    verifyOpen(intent, lease, (Long) row.get("version"));
                    // T2 relies on the unique order number. A missing-row FOR UPDATE here
                    // would acquire a gap lock and deadlock concurrent inserts in the same gap.
                    if (!allowed || expired(id)) {
                        abort(intent, allowed ? "EXPIRED" : "STOPPED", lease);
                        return false;
                    }
                    check(intent.get("required_mask").equals(intent.get("prepared_mask")));
                    var o = snap.order();
                    check(
                            o.getUserId().equals(row.get("user_id"))
                                    && o.getCheckoutFingerprint().equals(row.get("fingerprint")));
                    o.setPointsReservationNo((String) intent.get("reservation_no"));
                    check(snap.points() == null || o.getPointsReservationNo() != null);
                    check(snap.coupon() == null || intent.get("coupon_receipt") != null);
                    o.setCreatedAt(db.queryForObject("select now()", LocalDateTime.class));
                    check(orders.insert(o) == 1);
                    var lines = new ArrayList<OrderItemMessage>();
                    for (var item : snap.items()) {
                        check(items.insert(item) == 1);
                        lines.add(new OrderItemMessage(item.getSkuId(), item.getQuantity()));
                    }
                    ledger.begin(o, id);
                    outbox.enqueue(
                            "order",
                            o.getOrderNo(),
                            "order-created",
                            new OrderInventoryMessage(
                                    o.getOrderNo(),
                                    SnowflakeUtils.nextIdStr(),
                                    "order-created:" + o.getOrderNo(),
                                    lines));
                    fence(lease);
                    check(
                            db.update(
                                            """
update checkout_intent set decision='COMMIT',version=version+1,decided_at=now(6)
where intent_id=? and decision='OPEN' and deadline>now(6)
""",
                                            id)
                                    == 1);
                    finishDrive(id, lease);
                    return true;
                });
    }

    private boolean expired(String id) {
        return db.queryForObject(
                "select deadline<=now(6) from checkout_intent where intent_id=?",
                Boolean.class,
                id);
    }

    void expire(String id) {
        tx.executeWithoutResult(
                t -> {
                    boolean allowed = gate(route(id));
                    var intent = lock(id);
                    if ("OPEN".equals(intent.get("decision")) && (!allowed || expired(id)))
                        abort(intent, allowed ? "EXPIRED" : "STOPPED", null);
                });
    }

    private void noOrder(Map<String, Object> row) {
        check(
                db.queryForList(
                                "select id from `order` where order_no=? for update",
                                row.get("order_no"))
                        .isEmpty());
    }

    private void finishDrive(String id, Lease lease) {
        if (lease != null) {
            check(
                    db.update(
                                    """
update checkout_work set state='DONE',epoch=epoch+1 where intent_id=? and kind='DRIVE'
and state='RUNNING' and owner=? and epoch=? and lease_until>now(6)
""",
                                    id,
                                    lease.owner(),
                                    lease.epoch())
                            == 1);
            return;
        }
        db.update(
                "update checkout_work set state='DONE',epoch=epoch+1 where intent_id=? and"
                        + " kind='DRIVE'",
                id);
    }

    private void abort(Map<String, Object> intent, String reason, Lease lease) {
        noOrder(intent);
        String id = (String) intent.get("intent_id");
        check(
                db.update(
                                """
update checkout_intent set decision='ABORT',version=version+1,reason_code=?,decided_at=now(6)
where intent_id=? and decision='OPEN'
""",
                                reason,
                                id)
                        == 1);
        finishDrive(id, lease);
        int mask = (Integer) intent.get("required_mask");
        for (Asset a : Asset.values())
            if ((mask & (a == Asset.POINTS ? 1 : 2)) != 0)
                db.update("insert into checkout_work(intent_id,kind) values(?,?)", id, "UNDO_" + a);
    }

    Outcome outcome(String no) {
        return json.readValue(
                db.queryForObject(
                        """
select payload from checkout_outcome where order_no=?
union all select c.payload from checkout_legacy_cancel c join checkout_route r
using(order_no,user_id,generation,user_coupon_id)
where c.order_no=? and r.origin='LEGACY' and r.phase='CREATED'
""",
                        String.class,
                        no,
                        no),
                Outcome.class);
    }

    void send(String id, String kind) {
        Lease lease = claim(id, kind);
        if (lease == null) return;
        try {
            deliver(id, kind, lease);
        } catch (RuntimeException ex) {
            retry(lease, ex);
            throw ex;
        }
    }

    private void deliver(String id, String kind, Lease lease) {
        Asset asset = kind.endsWith("COUPON") ? Asset.COUPON : Asset.POINTS;
        Source s = source(route(id));
        String receipt;
        long revision;
        boolean undo = kind.startsWith("UNDO");
        if (undo) {
            check(s.decision() == Decision.ABORT);
            Abort sent = new Abort(snapshot(id).branch(asset).identity(), s.decisionVersion());
            var ack =
                    data(
                            peer(asset)
                                    .abort(
                                            token(asset, "abort"),
                                            sent.identity().branchKey(),
                                            sent));
            check(
                    ("OK".equals(ack.code())
                                    || "POINTS_INSUFFICIENT".equals(ack.code())
                                    || ack.code().matches("700100(0[4-8]|11)"))
                            && ack.seals(sent));
            receipt = ack.receiptNo();
            revision = 1;
        } else {
            check(s.decision() == Decision.COMMIT);
            var sent = outcome(s.orderNo());
            var ack = data(peer(asset).notifyOutcome(token(asset, "outcome"), s.orderNo(), sent));
            check(ack.confirms(sent, asset));
            receipt = ack.receiptNo();
            revision = sent.revision();
        }
        tx.executeWithoutResult(
                t -> {
                    if (undo) {
                        var intent = lock(id);
                        check(
                                "ABORT".equals(intent.get("decision"))
                                        && s.decisionVersion().equals(intent.get("version")));
                    } else check(ledger.lock(s.orderNo()).revision() >= revision);
                    fence(lease);
                    check(
                            db.update(
                                            """
update checkout_work set state=if(target_revision<=?,'DONE','READY'),acked_revision=greatest(acked_revision,?),
receipt_hash=?,next_at=now(6) where intent_id=? and kind=?
and state='RUNNING' and owner=? and epoch=? and lease_until>now(6)
and target_revision>=? and acked_revision<?
""",
                                            revision,
                                            revision,
                                            OrderCheckoutImpl.digest(receipt),
                                            id,
                                            kind,
                                            lease.owner(),
                                            lease.epoch(),
                                            revision,
                                            revision)
                                    == 1);
                });
    }

    void seal(Source s) {
        for (var a : s.assetHashes().keySet()) {
            var cmd = command(s, a);
            check(cmd.equals(data(peer(a).seal(token(a, "seal"), cmd))));
        }
        db.update(
                "update checkout_route set expires=null where order_no=? and phase='FAILED'",
                s.orderNo());
    }
}

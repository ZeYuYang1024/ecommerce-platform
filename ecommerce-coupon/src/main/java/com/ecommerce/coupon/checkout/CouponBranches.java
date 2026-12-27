package com.ecommerce.coupon.checkout;

import com.ecommerce.common.checkout.CheckoutV2;
import com.ecommerce.common.checkout.CheckoutV2.*;
import com.ecommerce.common.result.BusinessException;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.*;

import static com.ecommerce.coupon.checkout.CouponLedger.*;

@Service
@RequiredArgsConstructor
@ConditionalOnProperty(name="checkout.v2.enabled", havingValue="true")
public class CouponBranches {
    private final JdbcTemplate db;
    private final CouponLedger ledger;

    private record Row(Identity id, String state, String reason, String receipt, Long template,
                       BigDecimal discount, LocalDateTime used, Long version, long revision,
                       String outcomeHash, String releaseReceipt) {}

    private Row read(String key, boolean lock) {
        return db.query("SELECT * FROM checkout_branch WHERE branch_key=?" + (lock ? " FOR UPDATE" : ""),
                (rs,n) -> new Row(new Identity(rs.getInt("protocol"),rs.getString("branch_key"),
                        rs.getString("intent_id"),rs.getString("order_no"),rs.getLong("user_id"),
                        Asset.COUPON,rs.getString("resource_id"),rs.getString("payload_hash")),
                        rs.getString("state"),rs.getString("reason"),rs.getString("receipt_no"),
                        rs.getObject("template_id",Long.class),rs.getBigDecimal("discount"),
                        rs.getObject("used_at",LocalDateTime.class),rs.getObject("decision_version",Long.class),
                        rs.getLong("last_revision"),rs.getString("outcome_hash"),rs.getString("release_receipt")),
                key).stream().findFirst().orElse(null);
    }

    private Row lock(Identity id) {
        check(id.asset() == Asset.COUPON && id.resourceId().matches("[1-9][0-9]{0,18}"));
        db.update("""
                INSERT INTO checkout_branch(branch_key,order_no,protocol,intent_id,user_id,resource_id,
                    payload_hash,state,receipt_no) VALUES(?,?,?,?,?,?,?,'NEW',?)
                ON DUPLICATE KEY UPDATE branch_key=branch_key
                """,id.branchKey(),id.orderNo(),id.protocol(),id.intentId(),id.userId(),
                Long.parseLong(id.resourceId()),id.payloadHash(),UUID.randomUUID().toString());
        Row row = read(id.branchKey(),true);
        check(row != null && row.id.equals(id));
        return row;
    }

    private Receipt receipt(Row row) {
        State state = State.valueOf(row.state);
        return new Receipt(row.id,state,state == State.REJECTED ? row.reason : "OK",
                row.releaseReceipt == null ? row.receipt : row.releaseReceipt,
                row.template,row.discount,ledger.instant(row.used),row.version);
    }

    public Receipt get(String key) {
        Row row = read(key,false);
        if (row == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        return receipt(row);
    }

    @Transactional
    public Receipt prepare(Prepare command) {
        Identity id = command.identity();
        Row row = lock(id);
        if (!row.state.equals("NEW")) return receipt(row);
        Quote q = command.coupon();
        LocalDateTime used;
        try {
            used = ledger.hold(q.request().userCouponId(),id.userId(),id.orderNo(),q.templateId(),q);
        } catch (BusinessException rejected) {
            // Only pricing/availability can reject. A failed CAS or SQL error rolls back NEW.
            one(db.update("UPDATE checkout_branch SET state='REJECTED',reason=? WHERE branch_key=?",
                    Integer.toString(rejected.getErrorCode().getCode()),id.branchKey()));
            return receipt(read(id.branchKey(),true));
        }
        one(db.update("UPDATE checkout_branch SET state='HELD',template_id=?,discount=?,used_at=? WHERE branch_key=?",
                q.templateId(),q.discount(),used,id.branchKey()));
        return receipt(read(id.branchKey(),true));
    }

    private void verifyHeld(Row row) {
        var binding = ledger.binding(Long.parseLong(row.id.resourceId()),true);
        check(binding != null && binding.status() == 1 && row.id.orderNo().equals(binding.order())
                && binding.user() == row.id.userId() && binding.template() == row.template
                && row.used.equals(binding.used()));
    }

    @Transactional
    public Receipt abort(Abort abort) {
        ledger.releaseGate();
        Identity id = abort.identity();
        Row row = lock(id);
        if (row.state.equals("ABORTED")) {
            check(row.version == abort.decisionVersion());
            return receipt(row);
        }
        check(row.revision == 0);
        switch (row.state) {
            case "HELD" -> {
                verifyHeld(row);
                ledger.release(Long.parseLong(id.resourceId()),id.userId(),id.orderNo());
            }
            case "NEW", "REJECTED" -> { }
            default -> check(false);
        }
        one(db.update("UPDATE checkout_branch SET state='ABORTED',decision_version=?,release_receipt=? WHERE branch_key=?",
                abort.decisionVersion(),UUID.randomUUID().toString(),id.branchKey()));
        return receipt(read(id.branchKey(),true));
    }

    private String digest(Outcome o) {
        var fields = new ArrayList<>(Arrays.asList(o.target().name(),o.points().toString(),o.paidAmount().toPlainString(),
                o.refundOrigin(),o.refundTotal().toPlainString(),o.fullSuccess().toString()));
        fields.addAll(new TreeSet<>(o.refundNos()));
        return CheckoutV2.hash(fields);
    }

    @Transactional
    public Ack apply(Outcome o) {
        if (o.releaseCoupon()) ledger.releaseGate();
        String key = CheckoutV2.key(o.intentId(),Asset.COUPON);
        Row row = read(key,true);
        check(row != null && row.id.userId() == o.userId() && row.id.orderNo().equals(o.orderNo())
                && row.id.resourceId().equals(Objects.toString(o.userCouponId()))
                && Set.of("HELD","SPENT","RELEASED").contains(row.state));
        String proof = row.releaseReceipt;
        if (o.revision() == row.revision) check(digest(o).equals(row.outcomeHash));
        if (proof == null) verifyHeld(row);
        if (o.revision() > row.revision) {
            check(proof == null || o.releaseCoupon());
            check(!row.state.equals("SPENT") || o.target() != Target.WAITING);
            if (o.releaseCoupon() && proof == null) {
                ledger.release(o.userCouponId(),o.userId(),o.orderNo());
                proof = UUID.randomUUID().toString();
            }
            String state = o.releaseCoupon() ? "RELEASED" : o.target() == Target.WAITING ? "HELD" : "SPENT";
            one(db.update("""
                    UPDATE checkout_branch SET state=?,last_revision=?,outcome_hash=?,release_receipt=?
                    WHERE branch_key=? AND last_revision<?
                    """,state,o.revision(),digest(o),proof,key,o.revision()));
        }
        check(!o.releaseCoupon() || proof != null);
        return new Ack(o.orderNo(),o.intentId(),o.userId(),Asset.COUPON,o.revision(),proof == null ? row.receipt : proof);
    }
}

package com.ecommerce.member.checkout;

import com.ecommerce.common.checkout.CheckoutV2.*;
import com.ecommerce.member.dto.request.internal.*;
import com.ecommerce.member.dto.response.internal.PointsReserveResponse;
import com.ecommerce.member.service.*;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;
import java.util.*;

import static com.ecommerce.common.checkout.CheckoutV2.*;

@Service
@RequiredArgsConstructor
@Transactional
public class MemberLedger {
    final JdbcTemplate db;
    final ObjectMapper json;
    final PointsReservationService reservations;
    final PointsService points;
    final GrowthService growth;
    final RefundCompensationService refunds;

    public static class Conflict extends RuntimeException {}
    static void require(boolean ok) {
        if (!ok) throw new Conflict();
    }

    private void lock(String order) {
        db.update("INSERT INTO member_order_finance(order_no) VALUES(?) ON DUPLICATE KEY UPDATE order_no=order_no", order);
        require(order.equals(db.queryForObject("SELECT order_no FROM member_order_finance WHERE order_no=? FOR UPDATE", String.class, order)));
    }

    private void allowRelease() {
        require(Boolean.TRUE.equals(db.queryForObject("SELECT enabled FROM checkout_release_gate WHERE id=1 FOR SHARE", Boolean.class)));
    }

    public Receipt get(String key) {
        return db.query("SELECT * FROM checkout_branch WHERE branch_key=? FOR UPDATE", (r,i) ->
            new Receipt(json.readValue(r.getString("identity_json"),Identity.class), State.valueOf(r.getString("state")),
                r.getString("reason")==null ? "OK" : r.getString("reason"), r.getString("receipt_no"),
                null,null,null,r.getObject("decision_version",Long.class)),key).stream().findFirst().orElse(null);
    }

    private Receipt begin(Identity id) {
        require(id.asset()==Asset.POINTS && id.resourceId().equals(Long.toString(id.userId())));
        lock(id.orderNo());
        require(db.queryForList("SELECT order_no FROM checkout_legacy WHERE order_no=? FOR UPDATE",id.orderNo()).isEmpty());
        Receipt old=get(id.branchKey());
        if(old!=null) require(old.identity().equals(id));
        else {
            require(db.queryForList("SELECT branch_key FROM checkout_branch WHERE order_no=? FOR UPDATE",id.orderNo()).isEmpty());
            require(db.queryForList("SELECT id FROM points_reservation WHERE order_no=? FOR UPDATE",id.orderNo()).isEmpty());
            db.update("INSERT INTO checkout_branch(branch_key,order_no,user_id,identity_json,state) VALUES(?,?,?,?,'REJECTED')",
                id.branchKey(),id.orderNo(),id.userId(),json.writeValueAsString(id));
        }
        return old;
    }

    public Receipt prepare(Prepare p) {
        Identity id=p.identity();
        Receipt old=begin(id);
        if(old!=null) return old;
        int n=p.points().points();
        var balances=db.queryForList("SELECT available_points FROM member_profile WHERE user_id=? AND deleted=0 FOR UPDATE",Long.class,id.userId());
        if(!"ORDER_DEDUCTION".equals(p.points().scene()) || balances.isEmpty() || balances.getFirst()<n ||
            db.queryForObject("""
                SELECT COALESCE(SUM(amount-consumed_amount),0) FROM points_transaction
                WHERE user_id=? AND direction='EARN' AND (expire_at IS NULL OR expire_at>NOW())
                """,Long.class,id.userId())<n) {
            db.update("UPDATE checkout_branch SET reason=? WHERE branch_key=?",
                "ORDER_DEDUCTION".equals(p.points().scene())?"POINTS_INSUFFICIENT":"INVALID_SCENE",id.branchKey());
        } else {
            var hold=reservations.reserve(new PointsReserveRequest(id.userId(),id.orderNo(),p.points().scene(),n,id.branchKey()));
            require(db.update("UPDATE points_reservation SET checkout_key=?,expired_at=NULL WHERE reservation_no=? AND checkout_key IS NULL",
                    id.branchKey(),hold.getReservationNo())==1);
            db.update("UPDATE checkout_branch SET state='HELD',receipt_no=? WHERE branch_key=?",hold.getReservationNo(),id.branchKey());
        }
        return get(id.branchKey());
    }

    private void checkHold(Receipt r,int count) {
        var id=r.identity();
        int actual=db.queryForObject("""
            SELECT reserved_points FROM points_reservation WHERE checkout_key=? AND order_no=? AND user_id=?
            AND reservation_no=? AND scene_type='ORDER_DEDUCTION' FOR UPDATE
            """,Integer.class,id.branchKey(),id.orderNo(),id.userId(),r.receiptNo());
        require((count==0 || actual==count) && id.equals(identify(id.intentId(),id.orderNo(),id.userId(),new Points("ORDER_DEDUCTION",actual),null)));
        require(actual==db.queryForObject("""
            SELECT COALESCE(SUM(d.consume_points),0) FROM points_consume_detail d JOIN points_reservation p
            ON p.id=d.reservation_id WHERE p.checkout_key=? AND d.user_id=p.user_id
            """,Integer.class,id.branchKey()));
    }

    public Receipt abort(Abort a) {
        allowRelease();
        Identity id=a.identity();
        Receipt old=begin(id);
        if(old!=null) {
            if(old.seals(a)) return old;
            require(old.state()==State.REJECTED || old.state()==State.HELD);
            if(old.state()==State.HELD) {
                checkHold(old,0);
                reservations.release(new PointsReservationReleaseRequest(old.receiptNo(),"ABORT",id.branchKey()));
            }
        }
        db.update("""
            UPDATE checkout_branch SET state='ABORTED',receipt_no=COALESCE(receipt_no,UUID()),decision_version=?
            WHERE branch_key=? AND last_revision=0
            """,a.decisionVersion(),id.branchKey());
        Receipt result=get(id.branchKey());
        require(result.seals(a));
        return result;
    }

    public PointsReserveResponse legacy(LegacyCommand c, PointsReserveRequest request) {
        boolean seal=request==null;
        if(seal) allowRelease();
        lock(c.orderNo());
        require(db.queryForList("SELECT branch_key FROM checkout_branch WHERE order_no=? FOR UPDATE",c.orderNo()).isEmpty());
        if(db.queryForList("SELECT order_no FROM checkout_legacy WHERE order_no=? FOR UPDATE",c.orderNo()).isEmpty())
            require(db.queryForList("SELECT id FROM points_reservation WHERE order_no=? FOR UPDATE",c.orderNo()).isEmpty());
        db.update("INSERT INTO checkout_legacy(order_no,command_json) VALUES(?,?) ON DUPLICATE KEY UPDATE order_no=order_no",
            c.orderNo(),json.writeValueAsString(c));
        var row=db.queryForMap("SELECT command_json,sealed+0 sealed FROM checkout_legacy WHERE order_no=? FOR UPDATE",c.orderNo());
        require(c.equals(json.readValue(row.get("command_json").toString(),LegacyCommand.class)));
        if(!seal) {
            require(((Number)row.get("sealed")).intValue()==0);
            return reservations.reserve(request);
        }
        require(db.queryForList("SELECT id FROM points_reservation WHERE order_no=? AND (user_id<>? OR scene_type<>'ORDER_DEDUCTION' OR checkout_key IS NOT NULL) FOR UPDATE",
            c.orderNo(),c.userId()).isEmpty());
        var holds=db.queryForList("SELECT reservation_no FROM points_reservation WHERE order_no=? AND user_id=? AND checkout_key IS NULL FOR UPDATE",
            String.class,c.orderNo(),c.userId());
        require(holds.size()<=1);
        if(!holds.isEmpty()) reservations.release(new PointsReservationReleaseRequest(holds.getFirst(),"FAILED",c.payloadHash()));
        db.update("UPDATE checkout_legacy SET sealed=1 WHERE order_no=?",c.orderNo());
        return null;
    }

    public Ack apply(Outcome t,List<RefundEvidence> evidence) {
        String order=t.orderNo();
        if(t.cancelledOnce() || t.fullSuccess() || !t.refundNos().isEmpty()) allowRelease();
        lock(order);
        var row=db.queryForMap("SELECT applied_outcome,ack_no FROM member_order_finance WHERE order_no=? FOR UPDATE",order);
        boolean duplicate=false;
        if(row.get("applied_outcome")!=null) {
            Outcome old=json.readValue(row.get("applied_outcome").toString(),Outcome.class);
            require(old.intentId().equals(t.intentId()) && old.userId()==t.userId() && old.points().equals(t.points())
                && Objects.equals(old.userCouponId(),t.userCouponId()) && old.paidAmount().equals(t.paidAmount())
                && old.revision()<=t.revision() && (!old.acceptedPaid() || t.acceptedPaid())
                && (!old.cancelledOnce() || old.target()==t.target())
                && (old.target()!=Target.MANUAL_FULL_BEFORE_ACCEPT || old.target()==t.target())
                && t.refundNos().containsAll(old.refundNos()) && t.refundTotal().compareTo(old.refundTotal())>=0);
            if(old.revision()==t.revision()) {
                require(old.equals(t));
                duplicate=true;
            }
        }
        require(reconciles(t,evidence));
        for(var e:evidence) {
            db.update("INSERT INTO checkout_refund(refund_no,order_no,evidence) VALUES(?,?,?) ON DUPLICATE KEY UPDATE refund_no=refund_no",
                e.refundNo(),order,json.writeValueAsString(e));
            var prior=json.readValue(db.queryForObject("SELECT evidence FROM checkout_refund WHERE refund_no=? FOR UPDATE",String.class,e.refundNo()),RefundEvidence.class);
            require(prior.userId()==t.userId() && prior.paidAmount().equals(t.paidAmount()) && prior.refundNo().equals(e.refundNo()) && prior.orderNo().equals(order) && prior.paymentNo().equals(e.paymentNo()) && prior.refundAmount().equals(e.refundAmount())
                && prior.cumulativeRefundAmount().equals(e.cumulativeRefundAmount()));
        }
        require(new HashSet<>(db.queryForList("SELECT refund_no FROM checkout_refund WHERE order_no=? FOR UPDATE",
                String.class,order)).equals(t.refundNos()));
        if(duplicate) {
            require(db.queryForObject("""
                SELECT spent=COALESCE((SELECT amount FROM points_transaction WHERE biz_key=CONCAT('ORDER:',f.order_no,':SPEND')),0)
                AND restored=(SELECT COALESCE(SUM(amount),0) FROM points_transaction WHERE source_id=f.order_no AND source_type='REFUND' AND direction='EARN')
                AND reward=COALESCE((SELECT amount FROM points_transaction WHERE biz_key=CONCAT('ORDER:',f.order_no,':EARN')),0)
                AND reward_reversed=(SELECT COALESCE(SUM(amount),0) FROM points_transaction WHERE source_id=f.order_no AND source_type='REFUND' AND direction='SPEND')
                AND growth=COALESCE((SELECT amount FROM growth_transaction WHERE biz_key=CONCAT('ORDER:',f.order_no,':GROWTH')),0)
                AND growth_reversed=(SELECT COALESCE(-SUM(amount),0) FROM growth_transaction WHERE source_id=f.order_no AND source_type='ORDER_REFUND')
                FROM member_order_finance f WHERE order_no=? AND applied_revision=? AND partial_refund_amount=? AND fully_refunded=?
                """,Boolean.class,order,t.revision(),t.refundTotal(),t.fullSuccess()));
            db.update("UPDATE checkout_refund SET applied=1 WHERE order_no=?",order);
            return new Ack(order,t.intentId(),t.userId(),Asset.POINTS,t.revision(),row.get("ack_no").toString());
        }
        boolean spend=t.acceptedPaid() || t.target()==Target.MANUAL_FULL_BEFORE_ACCEPT;
        String prefix="ORDER:"+order+":";
        require(db.queryForList("SELECT order_no FROM checkout_legacy WHERE order_no=? FOR UPDATE",order).isEmpty());
        if(t.points()>0) {
            Receipt r=get(key(t.intentId(),Asset.POINTS));
            require(r!=null && r.identity().orderNo().equals(order) && r.identity().userId()==t.userId());
            checkHold(r,t.points());
            db.queryForList("SELECT id FROM member_profile WHERE user_id=? FOR UPDATE",t.userId());
            State next=r.state();
            if(spend) {
                require(next==State.HELD || next==State.SPENT || next==State.RESTORED);
                if(next==State.HELD) reservations.confirm(new PointsReservationConfirmRequest(r.receiptNo(),prefix+"SPEND"));
                next=t.fullSuccess()?State.RESTORED:State.SPENT;
            } else if(t.cancelledOnce()) {
                require(next==State.HELD || next==State.RELEASED);
                if(next==State.HELD) reservations.release(new PointsReservationReleaseRequest(r.receiptNo(),"CANCEL",prefix+"RELEASE"));
                next=State.RELEASED;
            } else require(next==State.HELD);
            db.update("UPDATE checkout_branch SET state=?,last_revision=? WHERE branch_key=?",next.name(),t.revision(),r.identity().branchKey());
        } else {
            require(db.queryForList("SELECT branch_key FROM checkout_branch WHERE order_no=? FOR UPDATE",order).isEmpty());
            require(db.queryForList("SELECT id FROM points_reservation WHERE order_no=? FOR UPDATE",order).isEmpty());
        }
        db.queryForList("SELECT id FROM member_profile WHERE user_id=? FOR UPDATE",t.userId());
        int yuan=t.paidAmount().toBigInteger().intValueExact();
        if(t.acceptedPaid() && yuan>0 && !t.fullSuccess()) {
            points.earn(t.userId(),yuan,"ORDER",order,prefix+"EARN","订单支付获得积分");
            growth.add(t.userId(),yuan,"ORDER",order,prefix+"GROWTH","订单支付获得成长值");
        }
        if(spend && !evidence.isEmpty()) refunds.applyVerified(t);
        String ack=UUID.randomUUID().toString();
        db.update("""
            UPDATE member_order_finance SET applied_revision=?,applied_outcome=?,ack_no=?,partial_refund_amount=?,fully_refunded=?,
            spent=?,restored=(SELECT COALESCE(SUM(amount),0) FROM points_transaction WHERE source_id=? AND source_type='REFUND' AND direction='EARN'),
            reward=COALESCE((SELECT amount FROM points_transaction WHERE biz_key=?),0),
            reward_reversed=(SELECT COALESCE(SUM(amount),0) FROM points_transaction WHERE source_id=? AND source_type='REFUND' AND direction='SPEND'),
            growth=COALESCE((SELECT amount FROM growth_transaction WHERE biz_key=?),0),
            growth_reversed=(SELECT COALESCE(-SUM(amount),0) FROM growth_transaction WHERE source_id=? AND source_type='ORDER_REFUND')
            WHERE order_no=?
            """,t.revision(),json.writeValueAsString(t),ack,t.refundTotal(),t.fullSuccess(),spend?t.points():0,
            order,prefix+"EARN",order,prefix+"GROWTH",order,order);
        db.update("UPDATE checkout_refund SET applied=1 WHERE order_no=?",order);
        return new Ack(order,t.intentId(),t.userId(),Asset.POINTS,t.revision(),ack);
    }
}

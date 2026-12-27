package com.ecommerce.member.checkout;

import com.ecommerce.common.checkout.CheckoutV2.*;
import com.ecommerce.common.result.Result;
import com.ecommerce.common.dto.*;
import com.ecommerce.member.client.*;
import com.ecommerce.member.dto.request.internal.*;
import com.ecommerce.member.dto.response.internal.PointsReserveResponse;
import com.ecommerce.member.service.*;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.env.Environment;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.ObjectMapper;
import java.util.*;
import static com.ecommerce.common.checkout.CheckoutV2.*;
import static com.ecommerce.member.checkout.MemberLedger.require;

@Slf4j
@RestController
@org.springframework.transaction.annotation.Transactional(propagation=org.springframework.transaction.annotation.Propagation.NEVER)
@RequiredArgsConstructor
@org.springframework.context.annotation.Conditional(CheckoutGuard.Serving.class)
public class CheckoutDriver {
    private final Environment env;
    private final HttpServletRequest request;
    private final MemberLedger ledger;
    private final CheckoutOrders orders;
    private final CheckoutPayments payments;
    private final OrderClient legacy;
    private final MemberOrderPaymentService benefits;
    private final RefundCompensationService compensation;
    private final JdbcTemplate db;
    private final ObjectMapper json;

    public static class Denied extends RuntimeException {}
    @ExceptionHandler(Denied.class)
    ResponseEntity<Void> denied() { return ResponseEntity.status(403).build(); }
    @ExceptionHandler(MemberLedger.Conflict.class)
    ResponseEntity<Void> conflict() { return ResponseEntity.status(409).build(); }

    private String token(String name) {
        return env.getProperty("checkout.v2.tokens."+name);
    }

    private void auth(String op) {
        var headers=Collections.list(request.getHeaders(TOKEN));
        if(headers.size()!=1 || !authorized(token("order-member-"+op),headers.getFirst())) throw new Denied();
    }

    private static <T> T data(Result<T> result) {
        require(result!=null && result.getCode()==200 && result.getData()!=null);
        return result.getData();
    }

    Source source(String order) {
        var s=data(orders.source(order,token("member-order-source")));
        require(order.equals(s.orderNo()));
        return s;
    }

    @PostMapping(BRANCH+"/prepare")
    public Result<Receipt> prepare(@PathVariable String key,@RequestBody Prepare p) {
        auth("prepare");
        require(key.equals(p.identity().branchKey()) && p.points()!=null);
        var id=p.identity();
        Source s=source(id.orderNo());
        require(s.origin()==Origin.V2 && id.intentId().equals(s.intentId()) && id.userId()==s.userId()
            && id.payloadHash().equals(s.assetHashes().get(Asset.POINTS)) && s.points()==p.points().points());
        if(s.decision()!=Decision.OPEN) {
            var existing=ledger.get(key);
            require(existing!=null && existing.identity().equals(id));
            return Result.ok(existing);
        }
        return Result.ok(ledger.prepare(p));
    }

    @PostMapping(BRANCH+"/abort")
    public Result<Receipt> abort(@PathVariable String key,@RequestBody Abort a) {
        auth("abort");
        var id=a.identity();
        require(key.equals(id.branchKey()));
        var s=source(id.orderNo());
        require(s.decision()==Decision.ABORT && s.decisionVersion()==a.decisionVersion()
            && id.intentId().equals(s.intentId()) && s.userId()==id.userId()
            && id.payloadHash().equals(s.assetHashes().get(Asset.POINTS)));
        return Result.ok(ledger.abort(a));
    }

    @GetMapping(BRANCH)
    public ResponseEntity<Result<Receipt>> get(@PathVariable String key) {
        auth("get");
        Receipt r=ledger.get(key);
        return r==null ? ResponseEntity.notFound().build() : ResponseEntity.ok(Result.ok(r));
    }

    private LegacyCommand command(String order,long user,String generation,int points) {
        String resource=Long.toString(user);
        return new LegacyCommand(order,user,generation,Asset.POINTS,resource,
            hash(List.of("legacy-v1",order,resource,generation,"POINTS",resource,Integer.toString(points))));
    }

    public PointsReserveResponse reserve(PointsReserveRequest p) {
        auth("legacy");
        var gen=Collections.list(request.getHeaders("X-Checkout-Generation"));
        require(gen.size()==1 && "ORDER_DEDUCTION".equals(p.getSceneType()) && ("reserve:"+p.getOrderNo()).equals(p.getIdempotencyKey()));
        var c=command(p.getOrderNo(),p.getUserId(),gen.getFirst(),p.getPoints());
        require(source(c.orderNo()).matchesLegacy(c,Phase.LEGACY_READY));
        return ledger.legacy(c,p);
    }

    public void inspectLegacy(com.ecommerce.member.entity.PointsReservation hold) {
        Source s=source(hold.getOrderNo());
        if(s.origin()!=Origin.LEGACY || s.phase()!=Phase.FAILED) return;
        require(s.userId()==hold.getUserId() && s.points()==hold.getReservedPoints());
        LegacyCommand c=command(s.orderNo(),s.userId(),s.generation(),s.points());
        require(s.matchesLegacy(c,Phase.FAILED));
        // A pre-migration hold without generation evidence stays quarantined.
        String saved=db.queryForObject("SELECT command_json FROM checkout_legacy WHERE order_no=?",String.class,c.orderNo());
        require(c.equals(json.readValue(saved,LegacyCommand.class)));
        ledger.legacy(c,null);
    }

    @PostMapping(ROOT+"/legacy/seal")
    public Result<LegacyCommand> seal(@RequestBody LegacyCommand c) {
        auth("seal");
        Source s=source(c.orderNo());
        require(s.matchesLegacy(c,Phase.FAILED) && command(c.orderNo(),c.userId(),c.generation(),s.points()).equals(c));
        ledger.legacy(c,null);
        return Result.ok(c);
    }

    @PostMapping(OUTCOME)
    public Result<Ack> outcome(@PathVariable String orderNo,@RequestBody Outcome t) {
        auth("outcome");
        require(orderNo.equals(t.orderNo()) && t.equals(latest(orderNo)));
        return Result.ok(apply(t,source(orderNo)));
    }

    private Outcome latest(String order) {
        Outcome t=data(orders.outcome(order,token("member-order-outcome")));
        require(order.equals(t.orderNo()));
        return t;
    }

    private RefundPage page(String order,String cursor) {
        return data(payments.refunds(order,cursor,100,token("member-payment-refund")));
    }

    static boolean association(Outcome t,OrderRefundedMessage m,Association a) {
        if(!Objects.equals(a.afterSaleId(),m.getAfterSaleId()) || !Objects.equals(a.manualRefundKey(),m.getManualRefundKey())
                || !Objects.equals(a.refundAttempt(),Integer.valueOf(0).equals(m.getRefundAttempt())?null:m.getRefundAttempt())) return false;
        if("COMPENSATION".equals(a.origin())) {
            return t.cancelledOnce() && t.fullSuccess() && "FULL".equals(m.getRefundType())
                    && a.requestKey().equals(t.orderNo()) && a.afterSaleId()==null && a.manualRefundKey()==null
                    && m.getRefundAttempt()==null && ("compensation-refund:"+t.orderNo()).equals(m.getIdempotencyKey());
        }
        if(!("payment-refund:"+t.orderNo()+":"+m.getRefundNo()).equals(m.getIdempotencyKey())) return false;
        if(a.manualRefundKey()!=null) return "MANUAL".equalsIgnoreCase(a.origin()) && a.requestKey().equals(a.manualRefundKey());
        return "AFTER_SALE".equals(a.origin()) && a.afterSaleId()!=null && a.requestKey().equals(a.afterSaleId()
                + (a.refundAttempt()==null ? "" : ":"+a.refundAttempt()));
    }

    private Ack apply(Outcome t,Source s) {
        require(s.decision()==Decision.COMMIT && t.intentId().equals(s.intentId()) && s.userId()==t.userId()
            && s.points()==t.points() && Objects.equals(s.userCouponId(),t.userCouponId()));
        Map<String,RefundEvidence> all=new HashMap<>();
        String cursor=null;
        Set<String> cursors=new HashSet<>();
        long deadline=System.nanoTime()+10_000_000_000L;
        do {
            require(cursors.add(cursor) && System.nanoTime()<deadline);
            var page=page(t.orderNo(),cursor);
            for(var e:page.items()) {
                var m=json.readValue(e.originalMessage(),OrderRefundedMessage.class);
                require(e.refundNo().equals(m.getRefundNo()) && e.orderNo().equals(m.getOrderNo()) && e.userId()==m.getUserId()
                    && "SUCCESS".equals(m.getRefundStatus()) && e.refundType().name().equals(m.getRefundType())
                    && e.cumulativeRefundAmount().compareTo(m.cumulativeAmount())==0
                    && e.associations().stream().anyMatch(a -> association(t,m,a)
                        && e.matches(t.orderNo(),t.userId(),t.paidAmount(),m.getRefundAmount(),a)));
                var old=all.put(e.refundNo(),e);
                require(old==null || old.equals(e));
            }
            cursor=page.nextCursor();
        } while(cursor!=null);
        var sorted=all.values().stream().sorted(Comparator.comparing(RefundEvidence::cumulativeRefundAmount)).toList();
        java.math.BigDecimal running=java.math.BigDecimal.ZERO;
        for(var item:sorted) {
            running=running.add(item.refundAmount());
            require(item.paymentNo().equals(sorted.getFirst().paymentNo())
                    && item.cumulativeRefundAmount().compareTo(running)==0);
        }
        return ledger.apply(t,sorted);
    }

    // An unresolved source must survive the broker's retry budget.
    public boolean route(String order,Object event) {
        db.update("INSERT INTO checkout_wakeup(order_no,event_type,payload) VALUES(?,?,?)",
                order,event.getClass().getSimpleName(),json.writeValueAsString(event));
        try {
            replay(order);
        } catch(RuntimeException ex) {
            log.warn("Durable member event pending order={} type={}",order,ex.getClass().getSimpleName());
        }
        return true;
    }

    private void replay(String order) {
        var events=db.queryForList("SELECT id,event_type,payload FROM checkout_wakeup WHERE order_no=? ORDER BY id LIMIT 100",order);
        Source s=source(order);
        if(s.origin()==Origin.V2) {
            if(s.decision()==Decision.COMMIT) apply(latest(order),s);
            else if(s.decision()!=Decision.ABORT) return;
        } else {
            require(s.phase()==Phase.CREATED);
            var o=data(legacy.getOrderForMember(order));
            require(order.equals(o.getOrderNo()) && o.getUserId()==s.userId());
            require(o.getStatus()!=null && o.getStatus()>=0 && o.getStatus()<=5);
            if(o.getStatus()==0) return; // Payment group may be ahead of the order group.
            if(s.points()>0) {
                require(Objects.equals(o.getPointsUsed(),s.points()));
                require(db.queryForObject("""
                    SELECT COUNT(*) FROM points_reservation WHERE order_no=? AND user_id=? AND checkout_key IS NULL
                    AND reserved_points=? AND scene_type='ORDER_DEDUCTION'
                    """,Integer.class,order,s.userId(),s.points())==1);
                if(o.getStatus()<=3) benefits.confirmPayment(o);
            }
            if(o.getStatus()==4) benefits.cancel(order);

            // A paid wakeup alone cannot settle a refunded order. Pull missing proof even
            // if the matching refund message sits beyond the first inbox page.
            if(o.getStatus()==5 && !Boolean.TRUE.equals(db.queryForObject(
                    "SELECT EXISTS(SELECT 1 FROM member_order_finance WHERE order_no=? AND fully_refunded=1)",Boolean.class,order))) {
                String next=null;
                Set<String> seen=new HashSet<>();
                boolean found=false;
                do {
                    require(seen.size()<10 && seen.add(next));
                    var batch=page(order,next);
                    for(var e:batch.items()) {
                        if(e.refundType()!=RefundType.FULL) continue;
                        require(e.orderNo().equals(order) && e.userId()==s.userId() && e.paidAmount().compareTo(o.getTotalAmount())==0);
                        var m=json.readValue(e.originalMessage(),OrderRefundedMessage.class);
                        require(e.refundNo().equals(m.getRefundNo()) && "SUCCESS".equals(m.getRefundStatus()));
                        if(("compensation-refund:"+order).equals(m.getIdempotencyKey())) benefits.cancel(order);
                        compensation.compensate(new RefundCompensationRequest(e.refundNo(),order,s.userId(),
                                e.refundAmount(),"FULL",m.getIdempotencyKey(),e.cumulativeRefundAmount()));
                        found=true;
                    }
                    next=batch.nextCursor();
                } while(!found && next!=null);
                if(!found) return;
            }
            for(var event:events) {
                switch(event.get("event_type").toString()) {
                    case "OrderInventoryMessage" -> {
                        require(o.getStatus()==4 || o.getStatus()==5);
                        benefits.cancel(order);
                    }
                    case "OrderPaidMessage" -> {
                        var m=json.readValue(event.get("payload").toString(),OrderPaidMessage.class);
                        if(s.points()==0 && Integer.valueOf(1).equals(m.getStatus()) && o.getStatus()>=1 && o.getStatus()<=3)
                            benefits.confirmPayment(o);
                    }
                    case "OrderRefundedMessage" -> {
                        var m=json.readValue(event.get("payload").toString(),OrderRefundedMessage.class);
                        if("SUCCESS".equals(m.getRefundStatus())) {
                            require(m.getUserId()==s.userId() && order.equals(m.getOrderNo()));
                            compensation.compensate(new RefundCompensationRequest(m.getRefundNo(),order,m.getUserId(),
                                m.getRefundAmount(),m.getRefundType(),m.getIdempotencyKey(),m.getCumulativeRefundAmount()));
                        }
                    }
                    default -> throw new MemberLedger.Conflict();
                }
            }
        }
        for(var event:events) db.update("DELETE FROM checkout_wakeup WHERE id=?",event.get("id"));
    }

    // Separate bounded lanes. Cursor CAS also prevents slow instances from overwriting a newer page.
    private String cursor(String lane) {
        return db.queryForObject("SELECT position_key FROM checkout_scan WHERE lane=?",String.class,lane);
    }

    private void advance(String lane,String before,String after,int count) {
        db.update("""
            UPDATE checkout_scan SET position_key=?,scanned=scanned+?
            WHERE lane=? AND position_key <=> ?
            """,after,count,lane,before);
    }

    @Scheduled(fixedDelayString="${checkout.v2.reconcile-ms:10000}",scheduler="memberRefundScheduler")
    public void scanRefunds() {
        String before=cursor("refund");
        var batch=page(null,before);
        for(var e:batch.items()) {
            if(db.queryForList("SELECT refund_no FROM checkout_refund WHERE refund_no=? AND applied=1",e.refundNo()).isEmpty()
                    && db.queryForList("SELECT order_no FROM member_order_finance WHERE order_no=? AND fully_refunded=1 AND applied_revision=0",e.orderNo()).isEmpty())
                db.update("""
                    INSERT INTO checkout_wakeup(order_no,event_type,payload)
                    SELECT ?,'OrderRefundedMessage',? WHERE NOT EXISTS
                    (SELECT 1 FROM checkout_wakeup WHERE order_no=? AND event_type='OrderRefundedMessage'
                        AND JSON_UNQUOTE(JSON_EXTRACT(payload,'$.refundNo'))=?)
                    """,e.orderNo(),e.originalMessage(),e.orderNo(),e.refundNo());
        }
        advance("refund",before,batch.nextCursor(),batch.items().size());
    }

    @Scheduled(fixedDelayString="${checkout.v2.reconcile-ms:10000}")
    public void scanOrders() {
        scan("event","SELECT DISTINCT order_no FROM checkout_wakeup WHERE order_no>?");
        scan("legacy","SELECT DISTINCT order_no FROM points_reservation WHERE status='RESERVED' AND checkout_key IS NULL AND order_no>?");
        scan("branch","SELECT order_no FROM checkout_branch WHERE state IN ('HELD','SPENT') AND order_no>?");
        scan("finance","SELECT order_no FROM member_order_finance WHERE applied_revision>0 AND fully_refunded=0 AND order_no>?");
    }

    private void scan(String lane,String sql) {
        String before=cursor(lane);
        var orders=db.queryForList(sql+" ORDER BY order_no LIMIT 100",String.class,Objects.toString(before,""));
        long deadline=System.nanoTime()+2_000_000_000L;
        int count=0;
        for(String order:orders) {
            try {
                replay(order);
            } catch(RuntimeException ex) {
                log.warn("Member reconciliation pending order={} type={}",order,ex.getClass().getSimpleName());
            }
            count++;
            if(System.nanoTime()>=deadline) break;
        }
        advance(lane,before,count==orders.size() && count<100 ? null : orders.get(count-1),count);
        if("event".equals(lane)) log.info("Member inbox {} attempted={}",db.queryForMap("""
                SELECT COUNT(*) backlog,COALESCE(TIMESTAMPDIFF(SECOND,MIN(created_at),NOW()),0) oldest_seconds
                FROM checkout_wakeup
                """),count);
    }

    public void reconcile() {
        scanRefunds();
        scanOrders();
    }
}

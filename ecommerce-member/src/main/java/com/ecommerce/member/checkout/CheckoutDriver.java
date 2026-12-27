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
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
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
@ConditionalOnProperty(name="checkout.v2.enabled",havingValue="true")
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

    private Ack apply(Outcome t,Source s) {
        require(s.decision()==Decision.COMMIT && t.intentId().equals(s.intentId()) && s.userId()==t.userId()
            && s.points()==t.points() && Objects.equals(s.userCouponId(),t.userCouponId()));
        Map<String,RefundEvidence> all=new HashMap<>();
        String cursor=null;
        Set<String> cursors=new HashSet<>();
        do {
            require(cursors.add(cursor));
            var page=page(t.orderNo(),cursor);
            for(var e:page.items()) {
                var m=json.readValue(e.originalMessage(),OrderRefundedMessage.class);
                require(e.refundNo().equals(m.getRefundNo()) && e.orderNo().equals(m.getOrderNo()) && e.userId()==m.getUserId()
                    && "SUCCESS".equals(m.getRefundStatus()) && e.refundType().name().equals(m.getRefundType())
                    && e.cumulativeRefundAmount().compareTo(m.cumulativeAmount())==0
                    && e.associations().stream().anyMatch(a -> (a.requestKey().equals(m.getIdempotencyKey())
                        || a.requestKey().equals(m.getManualRefundKey())
                        || (m.getAfterSaleId()!=null && a.requestKey().equals(m.getAfterSaleId()
                            + (m.getRefundAttempt()==null || m.getRefundAttempt()==0 ? "" : ":"+m.getRefundAttempt()))))
                        && Objects.equals(a.afterSaleId(),m.getAfterSaleId()) && Objects.equals(a.manualRefundKey(),m.getManualRefundKey())
                        && Objects.equals(a.refundAttempt(),Integer.valueOf(0).equals(m.getRefundAttempt())?null:m.getRefundAttempt())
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
            for(var event:events) {
                switch(event.get("event_type").toString()) {
                    case "OrderInventoryMessage" -> {
                        require(o.getStatus()==4 || o.getStatus()==5);
                        benefits.cancel(order);
                    }
                    case "OrderPaidMessage" -> {
                        var m=json.readValue(event.get("payload").toString(),OrderPaidMessage.class);
                        if(Integer.valueOf(1).equals(m.getStatus()) && o.getStatus()>=1 && o.getStatus()<=3)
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

    @Scheduled(fixedDelayString="${checkout.v2.reconcile-ms:60000}")
    public void reconcile() {
        String cursor=null;
        Set<String> seen=new HashSet<>();
        try {
            do {
                require(seen.add(cursor));
                var batch=page(null,cursor);
                for(var e:batch.items()) {
                    try {
                        if(db.queryForList("SELECT refund_no FROM checkout_refund WHERE refund_no=?",e.refundNo()).isEmpty()
                                && source(e.orderNo()).origin()==Origin.V2)
                            db.update("""
                                INSERT INTO checkout_wakeup(order_no,event_type,payload)
                                SELECT ?,'OrderRefundedMessage',? WHERE NOT EXISTS
                                (SELECT 1 FROM checkout_wakeup WHERE order_no=?)
                                """,e.orderNo(),e.originalMessage(),e.orderNo());
                    } catch(RuntimeException ex) {
                        log.warn("Refund lookup pending order={} type={}",e.orderNo(),ex.getClass().getSimpleName());
                    }
                }
                cursor=batch.nextCursor();
            } while(cursor!=null);
        } catch(RuntimeException ex) { log.warn("Refund scan incomplete: {}",ex.getClass().getSimpleName()); }
        for(String order:db.queryForList("""
            SELECT order_no FROM checkout_wakeup UNION SELECT order_no FROM checkout_branch WHERE state IN ('HELD','SPENT')
            UNION SELECT order_no FROM member_order_finance WHERE applied_revision>0 AND fully_refunded=0
            """,String.class)) {
            try {
                replay(order);
            } catch(RuntimeException ex) { log.warn("Member reconciliation pending order={} type={}",order,ex.getClass().getSimpleName()); }
        }
    }
}

package com.ecommerce.order.checkout;

import static com.ecommerce.order.checkout.LegacyScope.source;

import com.ecommerce.order.settlement.ActiveCheckout;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.SchedulingConfigurer;
import org.springframework.scheduling.config.ScheduledTaskRegistrar;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.util.*;

@Component
@ActiveCheckout
@RequiredArgsConstructor
@Slf4j
public class CheckoutRecovery implements SchedulingConfigurer {
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final CheckoutDriver driver;
    private final RoutedCheckout checkout;

    @Value("${checkout.v2.recovery:true}")
    private boolean enabled;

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
        scheduler.setPoolSize(4);
        scheduler.initialize();
        scheduler.scheduleWithFixedDelay(this::decisions, Duration.ofSeconds(1));
        scheduler.scheduleWithFixedDelay(() -> dispatch("kind='DRIVE'"), Duration.ofSeconds(1));
        scheduler.scheduleWithFixedDelay(
                () -> dispatch("kind in ('NOTIFY_MEMBER','UNDO_POINTS')"), Duration.ofSeconds(1));
        scheduler.scheduleWithFixedDelay(
                () -> dispatch("kind in ('NOTIFY_COUPON','UNDO_COUPON')"), Duration.ofSeconds(1));
    }

    private void safe(Runnable work) {
        try {
            work.run();
        } catch (RuntimeException failure) {
            log.warn("Checkout recovery pending type={}", failure.getClass().getSimpleName());
        }
    }

    public void scan() {
        decisions();
        dispatch("true");
    }

    private String after = "";

    private void decisions() {
        repair("DRIVE", "checkout_intent", "decision='OPEN'", "1");
        repair("UNDO_POINTS", "checkout_intent", "decision='ABORT' and required_mask&1=1", "1");
        repair("UNDO_COUPON", "checkout_intent", "decision='ABORT' and required_mask&2=2", "1");
        repair("NOTIFY_MEMBER", "checkout_outcome", "true", "revision");
        repair(
                "NOTIFY_COUPON",
                "checkout_outcome",
                "json_type(payload->'$.userCouponId') in ('INTEGER','STRING')",
                "revision");
        safe(
                () -> {
                    Long age =
                            db.queryForObject(
                                    "select timestampdiff(second,min(created_at),now(6)) from"
                                        + " checkout_intent where decision='OPEN'",
                                    Long.class);
                    if (age != null && age > 60)
                        log.warn("Oldest OPEN checkout ageSeconds={}", age);
                });
        var pending =
                db.queryForList(
                        """
select r.* from checkout_route r left join checkout_gate g on r.bucket_id=g.bucket_id
left join checkout_intent i on i.intent_id=r.intent_id
where r.order_no>? and ((r.phase='REGISTERED' and (r.expires<=now(6) or g.enabled=0 or g.generation<>r.generation))
   or (i.decision='OPEN' and (i.deadline<=now(6) or g.enabled=0 or g.generation<>r.generation))
   or (r.phase in ('LEGACY_READY','FAILED') and r.expires<=now(6)))
order by r.order_no limit 100
""",
                        after);
        after = pending.size() < 100 ? "" : (String) pending.getLast().get("order_no");
        for (var row : pending)
            safe(
                    () -> {
                        switch ((String) row.get("phase")) {
                            case "REGISTERED" ->
                                    checkout.attempt(
                                            (Long) row.get("user_id"),
                                            (String) row.get("client_request_id"),
                                            true);
                            case "ACCEPTED" -> driver.expire((String) row.get("intent_id"));
                            case "LEGACY_READY" -> failLegacy((String) row.get("order_no"));
                            case "FAILED" -> {
                                if (db.queryForList(
                                                "select generation from checkout_legacy_send where"
                                                        + " generation=?",
                                                row.get("generation"))
                                        .isEmpty()) {
                                    db.update(
                                            "update checkout_route set expires=null where"
                                                    + " generation=? and phase='FAILED'",
                                            row.get("generation"));
                                    return;
                                }
                                db.update(
                                        "update checkout_route set expires=now(6)+interval 15"
                                                + " second where order_no=? and expires<=now(6)",
                                        row.get("order_no"));
                                driver.seal(source(row));
                            }
                        }
                    });
    }

    private void dispatch(String filter) {
        for (var row :
                db.queryForList(
                        """
select intent_id,kind from checkout_work where %s and ((state='READY' and next_at<=now(6))
    or (state='RUNNING' and lease_until<=now(6))) order by next_at,intent_id limit 100
"""
                                .formatted(filter)))
            safe(
                    () -> {
                        String id = (String) row.get("intent_id"), kind = (String) row.get("kind");
                        if (kind.equals("DRIVE")) driver.drive(id);
                        else driver.send(id, kind);
                    });
    }

    private final Map<String, String> cursors = new HashMap<>();

    // Scan a bounded source page even when no tasks are missing. Never hold
    // range locks on the task index while reading the source.
    private void repair(String kind, String table, String predicate, String revision) {
        safe(
                () -> {
                    var page =
                            db.queryForList(
                                    """
select i.intent_id, coalesce((%s),false) and not exists (
    select 1 from checkout_work w where w.intent_id=i.intent_id and w.kind=?
) as missing
from %s i where i.intent_id>? order by i.intent_id limit 100
"""
                                            .formatted(predicate, table),
                                    kind,
                                    cursors.getOrDefault(kind, ""));
                    cursors.put(
                            kind,
                            page.size() < 100 ? "" : (String) page.getLast().get("intent_id"));
                    for (var row : page) {
                        if (((Number) row.get("missing")).intValue() != 1) continue;
                        String id = (String) row.get("intent_id");
                        safe(
                                () ->
                                        tx.executeWithoutResult(
                                                status -> {
                                                    // Recheck under the same source lock as T2/T3
                                                    // or outcome advancement.
                                                    var values =
                                                            db.queryForList(
                                                                    "select "
                                                                            + revision
                                                                            + " from "
                                                                            + table
                                                                            + " where intent_id=?"
                                                                            + " and ("
                                                                            + predicate
                                                                            + ") for update skip"
                                                                            + " locked",
                                                                    Long.class,
                                                                    id);
                                                    if (!values.isEmpty())
                                                        db.update(
                                                                """
insert into checkout_work(intent_id,kind,target_revision) values(?,?,?)
on duplicate key update kind=checkout_work.kind
""",
                                                                id,
                                                                kind,
                                                                values.getFirst());
                                                }));
                    }
                });
    }

    private void failLegacy(String no) {
        tx.executeWithoutResult(
                t -> {
                    if (db.queryForList(
                                    """
select order_no from checkout_route where order_no=? and phase='LEGACY_READY'
and expires<=now(6) for update skip locked
""",
                                    no)
                            .isEmpty()) return;
                    if (db.queryForList("select id from `order` where order_no=? for update", no)
                            .isEmpty())
                        db.update("update checkout_route set phase='FAILED' where order_no=?", no);
                });
    }
}

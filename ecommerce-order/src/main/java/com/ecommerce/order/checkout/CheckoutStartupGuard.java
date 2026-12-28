package com.ecommerce.order.checkout;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Runs during singleton creation, before the server and listeners start. */
@Component
public class CheckoutStartupGuard {
    public CheckoutStartupGuard(
            java.util.Optional<JdbcTemplate> template,
            org.springframework.core.env.Environment env,
            org.springframework.beans.factory.ObjectProvider<Quotes> quotes,
            @Value("${checkout.v2.enabled:false}") boolean enabled) {
        if (template.isEmpty() && !enabled) return; // non-database test contexts
        if (enabled) credentials(env);
        JdbcTemplate db = template.orElseThrow();
        if (enabled) {
            // All extant snapshots use one deployment key. Probe it before allowing workers to run.
            var sample =
                    db.queryForList(
                            """
                            select intent_id,snapshot,snapshot_hash from checkout_intent
                            where snapshot is not null order by intent_id limit 1
                            """);
            if (!sample.isEmpty()) {
                var row = sample.getFirst();
                quotes.getObject()
                        .open(
                                (String) row.get("intent_id"),
                                (byte[]) row.get("snapshot"),
                                (String) row.get("snapshot_hash"));
            }
        }
        verify(db, enabled);
    }

    static void credentials(org.springframework.core.env.Environment env) {
        var used = new java.util.HashSet<String>();
        for (String name :
                java.util.List.of(
                        "order-member-prepare",
                        "order-member-abort",
                        "order-member-outcome",
                        "order-member-seal",
                        "order-member-legacy",
                        "order-coupon-quote",
                        "order-coupon-prepare",
                        "order-coupon-abort",
                        "order-coupon-outcome",
                        "order-coupon-seal",
                        "order-coupon-legacy",
                        "order-payment-refund",
                        "member-order-source",
                        "member-order-outcome",
                        "coupon-order-source",
                        "coupon-order-outcome",
                        "payment-order-source")) {
            String value = env.getProperty("checkout.v2.tokens." + name);
            // A standalone payment JVM is optional in the three-service harness.
            if (value == null && name.equals("payment-order-source")) continue;
            if (!com.ecommerce.common.checkout.CheckoutV2.authorized(value, value)
                    || !used.add(value))
                throw new IllegalStateException("Invalid or reused checkout credential: " + name);
        }
        String key = env.getRequiredProperty("checkout.v2.snapshot-key");
        if (!key.matches("[A-Za-z0-9_-]{43}=?")
                || java.util.Base64.getUrlDecoder().decode(key).length != 32
                || !used.add(key)) throw new IllegalStateException("Invalid checkout snapshot key");
    }

    public static void verify(JdbcTemplate db, boolean enabled) {
        var tables =
                db.queryForList(
                        """
                        select table_name from information_schema.tables
                        where table_schema=database() and table_name like 'checkout!_%' escape '!'
                        """,
                        String.class);
        if (tables.isEmpty() && !enabled) {
            if (db.queryForObject(
                            """
select count(*) from information_schema.columns where table_schema=database()
and table_name='order' and column_name='client_request_id'
""",
                            Integer.class)
                    == 0) return;
            // A pre-migration database may still be running the default legacy path.
            if (!db.queryForList(
                            "select 1 from `order` where client_request_id regexp"
                                    + " '^v2_[0-9a-f]{32}$' limit 1")
                    .isEmpty())
                throw new IllegalStateException("Missing checkout barriers for signed orders");
            return;
        }
        if (!tables.containsAll(
                java.util.List.of(
                        "checkout_activation",
                        "checkout_route",
                        "checkout_gate",
                        "checkout_intent",
                        "checkout_work",
                        "checkout_legacy_send",
                        "checkout_legacy_cancel",
                        "checkout_outcome",
                        "checkout_refund",
                        "checkout_inbox",
                        "checkout_gate_log",
                        "checkout_payment_scan",
                        "checkout_payment_gap",
                        "checkout_refund_request")))
            throw new IllegalStateException("Incomplete checkout schema");
        boolean active =
                db.queryForObject(
                        "select activated from checkout_activation where id=1", Boolean.class);
        if (!enabled) {
            if (active
                    || !db.queryForList(
                                    "select 1 from checkout_route where origin in ('V2','LEGACY')"
                                            + " limit 1")
                            .isEmpty())
                throw new IllegalStateException(
                        "Checkout already active. Stop admission through checkout_gate.");
            return;
        }
        if (!active
                && !db.queryForList(
                                "select 1 from checkout_route where origin in ('V2','LEGACY') limit"
                                        + " 1")
                        .isEmpty())
            throw new IllegalStateException("Checkout activation marker lost");
        if (db.queryForObject(
                                "select count(*) from checkout_gate where bucket_id between 0 and"
                                        + " 99",
                                Integer.class)
                        != 100
                || !db.queryForList(
                                """
select r.order_no from checkout_route r left join checkout_intent i
on i.intent_id=r.intent_id and i.order_no=r.order_no
where r.origin='V2' and r.phase in ('ACCEPTED','CLOSED') and i.intent_id is null limit 1
""")
                        .isEmpty()) throw new IllegalStateException("Incomplete checkout barriers");
        // Check both directions in a single consistent statement. Do not infer a missing route's
        // protocol.
        if (!db.queryForList(
                        """
select 1 from checkout_intent i
left join checkout_route r on r.intent_id=i.intent_id and r.order_no=i.order_no
left join `order` o on o.order_no=i.order_no
left join checkout_outcome f on f.intent_id=i.intent_id and f.order_no=i.order_no
where r.order_no is null or r.origin<>'V2'
   or r.phase not in ('ACCEPTED','CLOSED') or (r.phase='CLOSED' and i.decision<>'ABORT')
   or (i.decision='COMMIT' and (o.id is null or o.id<>i.order_id or o.user_id<>r.user_id
       or not(o.client_request_id <=> r.client_request_id) or f.intent_id is null))
   or (i.decision<>'COMMIT' and (o.id is not null or f.intent_id is not null))
union all
select 1 from checkout_outcome f left join checkout_intent i
    on f.intent_id=i.intent_id and f.order_no=i.order_no where i.intent_id is null
union all
select 1 from `order` o left join checkout_route r on r.order_no=o.order_no
where o.deleted=0 and (r.order_no is null or r.user_id<>o.user_id
    or (r.origin='V2' and r.phase<>'ACCEPTED'))
union all
select 1 from checkout_route r left join `order` o on r.order_no=o.order_no
where r.origin='LEGACY' and r.phase='CREATED' and o.id is null
limit 1
""")
                .isEmpty())
            throw new IllegalStateException("Inconsistent checkout order, route or intent");
        db.update("update checkout_activation set activated=true where id=1");
    }
}

package com.ecommerce.order.checkout;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Runs during singleton creation, before the server and listeners start. */
@Component
public class CheckoutStartupGuard {
    public CheckoutStartupGuard(
            java.util.Optional<JdbcTemplate> template,
            @Value("${checkout.v2.enabled:false}") boolean enabled) {
        if (template.isEmpty() && !enabled) return; // non-database test contexts
        verify(template.orElseThrow(), enabled);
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
        db.update("update checkout_activation set activated=true where id=1");
    }
}

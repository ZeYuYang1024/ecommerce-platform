package com.ecommerce.member.checkout;

import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.env.Environment;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import static com.ecommerce.common.checkout.CheckoutV2.authorized;

@Component
public class CheckoutGuard {
    static boolean configured(Environment env) {
        return env.getProperty("checkout.v2.enabled", Boolean.class, false)
                || !env.getProperty("checkout.v2.tokens.member-order-source","").isBlank();
    }

    public static class Serving implements Condition {
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            return configured(context.getEnvironment());
        }
    }

    public CheckoutGuard(JdbcTemplate db, Environment env) {
        boolean migrated=db.queryForObject("""
            SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE()
            AND table_name IN ('checkout_guard','checkout_branch','checkout_release_gate','checkout_scan')
            """,Integer.class)>0;
        if(!migrated && !configured(env)) return;
        boolean active=db.queryForObject("SELECT active FROM checkout_guard WHERE id=1",Boolean.class);
        if(!configured(env)) {
            if(active || db.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM checkout_branch) OR EXISTS(SELECT 1 FROM checkout_legacy)
                OR EXISTS(SELECT 1 FROM member_order_finance WHERE applied_revision>0)
                """,Boolean.class)) throw new IllegalStateException("Member checkout recovery credentials required");
            return;
        }
        for(String op:new String[]{"member-order-source","member-order-outcome","member-payment-refund",
                "order-member-prepare","order-member-abort","order-member-get","order-member-outcome",
                "order-member-seal","order-member-legacy"}) {
            String token=env.getProperty("checkout.v2.tokens."+op);
            if(!authorized(token,token)) throw new IllegalStateException("Missing member checkout credential "+op);
        }
        if(db.queryForObject("SELECT COUNT(*) FROM checkout_release_gate WHERE id=1",Integer.class)!=1
                || db.queryForObject("SELECT COUNT(*) FROM checkout_scan",Integer.class)!=5)
            throw new IllegalStateException("Incomplete member checkout recovery schema");
        db.update("UPDATE checkout_guard SET active=1 WHERE id=1");
    }
}

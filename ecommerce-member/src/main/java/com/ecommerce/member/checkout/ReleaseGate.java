package com.ecommerce.member.checkout;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.*;

@Component
@RequiredArgsConstructor
@org.springframework.context.annotation.Conditional(CheckoutGuard.Serving.class)
public class ReleaseGate {
    private final JdbcTemplate db;

    @Transactional(propagation=Propagation.MANDATORY)
    public void check() {
        MemberLedger.require(Boolean.TRUE.equals(db.queryForObject(
            "SELECT enabled FROM checkout_release_gate WHERE id=1 FOR SHARE",Boolean.class)));
    }
}

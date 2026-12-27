package com.ecommerce.member.checkout;

import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.*;

@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name="checkout.v2.enabled",havingValue="true")
public class ReleaseGate {
    private final JdbcTemplate db;

    @Transactional(propagation=Propagation.MANDATORY)
    public void check() {
        MemberLedger.require(Boolean.TRUE.equals(db.queryForObject(
            "SELECT enabled FROM checkout_release_gate WHERE id=1 FOR SHARE",Boolean.class)));
    }
}

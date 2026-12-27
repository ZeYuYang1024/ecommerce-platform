package com.ecommerce.order.checkout;

import com.ecommerce.order.settlement.ActiveCheckout;

import lombok.RequiredArgsConstructor;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@ActiveCheckout
@RequiredArgsConstructor
public class CheckoutGate {
    private final JdbcTemplate db;

    /** Operations only. Reopen requires external reconciliation and its audit ticket. */
    @Transactional
    public long change(int bucket, long expected, boolean enable, String ticket) {
        LegacyScope.check(ticket != null && !ticket.isBlank());
        LegacyScope.check(
                db.queryForObject(
                        """
                        select generation=? and enabled<>? from checkout_gate where bucket_id=? for update
                        """,
                        Boolean.class,
                        expected,
                        enable,
                        bucket));
        if (enable) {
            LegacyScope.check(
                    db.queryForList(
                                    """
                                    select r.intent_id from checkout_route r
                                    left join checkout_intent i on r.intent_id=i.intent_id
                                    where r.bucket_id=? and (
                                      r.phase='REGISTERED' or i.decision is null or i.decision='OPEN' or
                                      (i.decision='ABORT' and (
                                        (i.required_mask&1=1 and not exists(select 1 from checkout_work w where w.intent_id=i.intent_id
                                            and kind='UNDO_POINTS' and state='DONE' and receipt_hash is not null))
                                        or (i.required_mask&2=2 and not exists(select 1 from checkout_work w where w.intent_id=i.intent_id
                                            and kind='UNDO_COUPON' and state='DONE' and receipt_hash is not null)))))
                                    limit 1
                                    """,
                                    bucket)
                            .isEmpty());
        }
        LegacyScope.check(
                db.update(
                                "update checkout_gate set generation=generation+1,enabled=? where"
                                    + " bucket_id=? and generation=?",
                                enable,
                                bucket,
                                expected)
                        == 1);
        db.update(
                "insert into checkout_gate_log(bucket_id,generation,enabled,ticket)"
                    + " values(?,?,?,?)",
                bucket,
                expected + 1,
                enable,
                ticket);
        return expected + 1;
    }
}

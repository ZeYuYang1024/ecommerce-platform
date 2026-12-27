package com.ecommerce.common.checkout;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;
import static com.ecommerce.common.checkout.CheckoutV2.*;
import static org.junit.jupiter.api.Assertions.*;

class CheckoutV2Test {
    private static final Instant END = Instant.parse("2026-12-27T00:00:00Z");
    private static final BigDecimal ONE = BigDecimal.ONE;
    private static final BigDecimal ZERO = BigDecimal.ZERO;

    @Test
    void sortedFixedScaleAndWireRoundTrip() {
        var totals = new LinkedHashMap<Long, BigDecimal>();
        totals.put(12L, ONE);
        totals.put(2L, ONE);
        var q = new Quote(new QuoteRequest(1, 2, BigDecimal.TEN, totals), 4, "a".repeat(64), ONE, END);
        totals.clear();
        var id = identify("I", "C", 1, null, q);
        var sent = new Prepare(id, null, q);
        var mapper = JsonMapper.builder().build();
        assertEquals(sent, mapper.readValue(mapper.writeValueAsString(sent), Prepare.class));
        assertEquals(List.of(2L,12L), List.copyOf(q.request().merchantSubtotals().keySet()));
        var q2 = new Quote(new QuoteRequest(1, 2, new BigDecimal("10.00"),
                Map.of(2L, ONE, 12L, ONE)), 4, q.ruleHash(), ONE, END);
        assertEquals(id, identify("I", "C", 1, null, q2));
        assertThrows(IllegalArgumentException.class, () -> new Prepare(id, null,
                new Quote(q.request(), 4, q.ruleHash(), ZERO, END)));
        assertTrue(new Receipt(id, State.HELD, "OK", "R", 4L, ONE, END.minusSeconds(1), null).confirms(sent));
        assertNotEquals(hash(Arrays.asList(null,"")), hash(Arrays.asList("",null)));
        assertThrows(ArithmeticException.class, () -> new QuoteRequest(1, 2, new BigDecimal("0.001"), totals));
    }

    @Test
    void staleOrForeignResponsesCannotCompleteWork() {
        var p = new Points("ORDER", 200);
        var id = identify("I", "C", 1, p, null);
        assertThrows(IllegalArgumentException.class, () -> new Prepare(id, new Points("ORDER", 201), null));
        var r = new Receipt(id, State.ABORTED, "OK", "A", null, null, null, 2L);
        assertTrue(r.seals(new Abort(id, 2)));
        assertFalse(r.seals(new Abort(id, 3)));
        assertFalse(r.seals(new Abort(identify("I", "C", 2, p, null), 2)));
        var source = new Source("C", 1, Origin.LEGACY, Phase.LEGACY_READY, "a", null, null, null,
                Map.of(Asset.POINTS, id.payloadHash()), null, 200);
        assertFalse(source.matchesLegacy(new LegacyCommand("C", 1, "b", Asset.POINTS, "1", id.payloadHash()),
                Phase.LEGACY_READY));
    }

    @Test
    void cancellationAndZeroRefundNeedExplicitFacts() {
        var o = new Outcome("C","I",1,3,Target.CANCELLED_AFTER_PAY,true,true,true,2L,200,
                ONE,"AUTO",ONE,true,Set.of("R"));
        assertFalse(new Ack("C","I",1,Asset.COUPON,2,"A").confirms(o, Asset.COUPON));
        assertThrows(IllegalArgumentException.class, () -> new Outcome("C","I",1,3,
                Target.CANCELLED_AFTER_PAY,true,true,false,2L,200,ONE,"AUTO",ONE,true,Set.of("R")));
        assertThrows(IllegalArgumentException.class, () -> new Outcome("C","I",1,3,
                Target.MANUAL_FULL_BEFORE_ACCEPT,false,false,false,null,200,ZERO,"MANUAL",ZERO,true,Set.of()));
        var request = new Association("key",null,"m",1,"MANUAL");
        var e = new RefundEvidence("P","R","C",1,ZERO,ZERO,ZERO,RefundType.FULL,
                "SUCCESS",END,List.of(request),"{}");
        var manual = new Outcome("C","I",1,3,Target.MANUAL_FULL_BEFORE_ACCEPT,false,false,false,
                null,200,ZERO,"MANUAL",ZERO,true,Set.of("R"));
        assertTrue(reconciles(manual,List.of(e)));
        assertFalse(reconciles(manual,List.of()));
        assertFalse(reconciles(manual,List.of(e,e)));
        assertTrue(e.matches("C",1,ZERO,ZERO,request));
        assertFalse(e.matches("C",1,ZERO,ZERO,new Association("key",null,"m",2,"MANUAL")));
        assertThrows(IllegalArgumentException.class, () -> new RefundEvidence("P","R","C",1,ZERO,ZERO,ZERO,
                RefundType.FULL,"FAILED",END,List.of(request),"{}"));
    }

    @Test
    void serviceSecretIsFailClosed() {
        String token = "a".repeat(32);
        assertTrue(authorized(token, token));
        assertFalse(authorized(null,null));
        assertFalse(authorized("", ""));
        assertFalse(authorized(token,token + "," + token));
    }
}

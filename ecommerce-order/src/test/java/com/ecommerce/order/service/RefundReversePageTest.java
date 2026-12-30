package com.ecommerce.order.service;

import com.ecommerce.common.checkout.CheckoutV2.*;
import com.ecommerce.common.result.Result;
import com.ecommerce.order.client.CheckoutPeers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RefundReversePageTest {
    private static final String TOKEN = "a".repeat(32);
    private static final String SCAN = "select * from checkout_payment_scan where scan_id=1";
    private static final String ROUTE = "select origin from checkout_route where order_no=?";
    private static final String GAP = "insert into checkout_payment_gap(refund_no,order_no,reason) values(?,?,?) "
            + "on duplicate key update reason=?";
    private static final String ADVANCE =
            "update checkout_payment_scan set cursor_value=?,epoch=epoch+1 where scan_id=1 and epoch=?";

    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final AfterSaleService sales = mock(AfterSaleService.class);
    private final CheckoutPeers.Payment payments = mock(CheckoutPeers.Payment.class);
    private final RefundRecovery recovery = new RefundRecovery(db, sales, JsonMapper.builder().build(), payments);

    @BeforeEach
    void resumeScan() {
        ReflectionTestUtils.setField(recovery, "token", TOKEN);
        when(db.queryForMap(SCAN)).thenReturn(Map.of("cursor_value", "current", "epoch", 17L));
    }

    private static RefundEvidence evidence(String order, String refund) {
        return new RefundEvidence("payment-" + order, refund, order, 7, BigDecimal.TEN,
                BigDecimal.TEN, BigDecimal.TEN, RefundType.FULL, "SUCCESS", Instant.EPOCH,
                List.of(new Association("request-" + refund, null, refund, 1, "MANUAL")), "ok");
    }

    private void mixedPage() {
        var items = List.of(evidence("legacy", "R1"), evidence("unknown", "R2"), evidence("v2", "R3"));
        when(payments.refunds(TOKEN, null, "current", 100)).thenReturn(Result.ok(new RefundPage(items, "next")));
        when(db.queryForList(ROUTE, String.class, "legacy")).thenReturn(List.of("LEGACY"));
        when(db.queryForList(ROUTE, String.class, "unknown")).thenReturn(List.of());
        when(db.queryForList(ROUTE, String.class, "v2")).thenReturn(List.of("V2"));
        when(payments.refunds(TOKEN, "v2", null, 100)).thenReturn(Result.fail(503, "unavailable"));
    }

    private InOrder verifyPageRead() {
        var calls = inOrder(db, payments);
        calls.verify(db).queryForMap(SCAN);
        calls.verify(payments).refunds(TOKEN, null, "current", 100);
        return calls;
    }

    private InOrder verifyMixedPageWrites() {
        var calls = verifyPageRead();
        calls.verify(db).queryForList(ROUTE, String.class, "legacy");
        calls.verify(db).queryForList(ROUTE, String.class, "unknown");
        calls.verify(db).update(GAP, "R2", "unknown", "SOURCE_UNKNOWN", "SOURCE_UNKNOWN");
        calls.verify(db).queryForList(ROUTE, String.class, "v2");
        calls.verify(payments).refunds(TOKEN, "v2", null, 100);
        calls.verify(db).update(GAP, "R3", "v2", "EVIDENCE_UNRESOLVED", "EVIDENCE_UNRESOLVED");
        return calls;
    }

    @Test
    void advancesOnceWithOriginalEpochAfterBothGaps() {
        mixedPage();
        recovery.reversePage();
        verifyMixedPageWrites().verify(db).update(ADVANCE, "next", 17L);
        verify(db, times(1)).update(ADVANCE, "next", 17L);
        verifyNoMoreInteractions(db, payments, sales);
    }

    @Test
    void propagatesSecondGapFailureWithoutAdvancing() {
        mixedPage();
        var failure = new IllegalStateException("gap write failed");
        when(db.update(GAP, "R3", "v2", "EVIDENCE_UNRESOLVED", "EVIDENCE_UNRESOLVED")).thenThrow(failure);

        assertSame(failure, assertThrows(IllegalStateException.class, recovery::reversePage));
        verifyMixedPageWrites();
        verifyNoMoreInteractions(db, payments, sales);
    }

    private void assertRejectedBeforeRouting(Result<RefundPage> response) {
        when(payments.refunds(TOKEN, null, "current", 100)).thenReturn(response);
        assertThrows(IllegalStateException.class, recovery::reversePage);
        verifyPageRead();
        verifyNoMoreInteractions(db, payments, sales);
    }

    @Test
    void rejectsFailedGlobalRequest() {
        assertRejectedBeforeRouting(Result.fail(503, "unavailable"));
    }

    @Test
    void rejectsRepeatedCursorOnNonEmptyPage() {
        assertRejectedBeforeRouting(Result.ok(new RefundPage(List.of(evidence("unknown", "R2")), "current")));
    }
}

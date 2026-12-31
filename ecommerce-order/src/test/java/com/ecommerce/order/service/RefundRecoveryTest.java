package com.ecommerce.order.service;

import com.ecommerce.common.checkout.CheckoutV2.*;
import com.ecommerce.common.result.Result;
import com.ecommerce.order.client.CheckoutPeers;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RefundRecoveryTest {
    private static final String TOKEN = "a".repeat(32);
    private static final String ORDER = "order-1";
    private static final String QUERY = "select payload from checkout_outcome where order_no=?";
    private static final BigDecimal PAID = BigDecimal.valueOf(100);

    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final AfterSaleService sales = mock(AfterSaleService.class);
    private final CheckoutPeers.Payment payments = mock(CheckoutPeers.Payment.class);
    private final JsonMapper json = JsonMapper.builder().build();
    private final RefundRecovery recovery = new RefundRecovery(db, sales, json, payments);

    private final RefundEvidence first = evidence(ORDER, "R3", 50, 50, "first");
    private final RefundEvidence second = evidence(ORDER, "R2", 20, 70, "second");
    private final RefundEvidence last = evidence(ORDER, "R1", 30, 100, "last");

    private static RefundEvidence evidence(
            String order, String refund, int amount, int cumulative, String message) {
        return new RefundEvidence(
                "payment-" + order, refund, order, 7, PAID,
                BigDecimal.valueOf(amount), BigDecimal.valueOf(cumulative),
                cumulative == 100 ? RefundType.FULL : RefundType.PARTIAL,
                "SUCCESS", Instant.EPOCH, List.of(new Association(
                        "request-" + refund, null, refund, 1, "MANUAL")), message);
    }

    private record Page(String cursor, Result<RefundPage> response) {}

    private static Page page(String cursor, String next, RefundEvidence... items) {
        return new Page(cursor, Result.ok(new RefundPage(List.of(items), next)));
    }

    private void expectPages(Page... pages) {
        ReflectionTestUtils.setField(recovery, "token", TOKEN);
        when(payments.refunds(any(), any(), any(), anyInt())).thenAnswer(invocation -> {
            int index = mockingDetails(payments).getInvocations().size() - 1;
            assertTrue(index < pages.length, "Unexpected extra payment request");
            assertArrayEquals(new Object[] {TOKEN, ORDER, pages[index].cursor(), 100},
                    invocation.getArguments());
            verifyNoInteractions(sales, db);
            return pages[index].response();
        });
    }

    private void completePages(String lastRefundNo) {
        expectPages(page(null, "A", last, first), page("A", null, first, second));
        var outcome = new Outcome(ORDER, "intent", 7, 4, Target.PAID, true, false, false,
                null, 0, PAID, "MANUAL", PAID, true,
                Set.of(first.refundNo(), second.refundNo(), lastRefundNo));
        when(db.queryForObject(QUERY, String.class, ORDER)).thenReturn(json.writeValueAsString(outcome));
    }

    private void verifySubmissionAndRead() {
        verify(payments, times(2)).refunds(any(), any(), any(), anyInt());
        var order = inOrder(sales, db);
        order.verify(sales).verifiedRefund(first);
        order.verify(sales).verifiedRefund(second);
        order.verify(sales).verifiedRefund(last);
        order.verify(db).queryForObject(QUERY, String.class, ORDER);
        verifyNoMoreInteractions(payments, sales, db);
    }

    @Test
    void submitsUniqueRefundsByCumulativeAmountAfterCollectingAllPages() {
        completePages(last.refundNo());
        recovery.reconcile(ORDER);
        verifySubmissionAndRead();
    }

    @Test
    void rejectsDifferentRefundSetAfterSubmissionAndRead() {
        completePages("replacement");
        var error = assertThrows(IllegalStateException.class, () -> recovery.reconcile(ORDER));
        assertEquals("Payment evidence set mismatch", error.getMessage());
        verifySubmissionAndRead();
    }

    private void assertCollectionFails(Page... pages) {
        expectPages(pages);
        assertThrows(IllegalStateException.class, () -> recovery.reconcile(ORDER));
        verify(payments, times(pages.length)).refunds(any(), any(), any(), anyInt());
        verifyNoMoreInteractions(payments);
        verifyNoInteractions(sales, db);
    }

    @Test
    void rejectsConflictingDuplicateOnSecondPage() {
        var conflict = evidence(ORDER, first.refundNo(), 50, 50, "changed");
        assertCollectionFails(page(null, "A", first), page("A", null, conflict));
    }

    @Test
    void rejectsDifferentOrderOnSecondPage() {
        var foreign = evidence("order-2", "R4", 20, 20, "foreign");
        assertCollectionFails(page(null, "A", first), page("A", null, foreign));
    }

    @Test
    void rejectsFailedSecondPage() {
        assertCollectionFails(page(null, "A", first), new Page("A", Result.fail(503, "unavailable")));
    }

    @Test
    void rejectsNonAdjacentCursorCycleBeforeFourthRequest() {
        assertCollectionFails(page(null, "A", first), page("A", "B", second), page("B", "A", last));
    }
}

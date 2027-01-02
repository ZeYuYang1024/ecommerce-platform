package com.ecommerce.payment.service;

import com.ecommerce.common.checkout.CheckoutV2.Association;
import com.ecommerce.common.checkout.CheckoutV2.RefundEvidence;
import com.ecommerce.common.checkout.CheckoutV2.RefundPage;
import com.ecommerce.common.checkout.CheckoutV2.RefundType;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RefundLedgerPageTest {
    private static final RefundEvidence PARTIAL = new RefundEvidence(
            "pay-A", "r1", "A", 701L, money(17), money(3), money(3), RefundType.PARTIAL,
            "SUCCESS", Instant.ofEpochMilli(1700000000123L),
            List.of(new Association("A:first", null, "A:first", null, "MANUAL")), "{\"refund\":\"r1\"}");
    private static final RefundEvidence FULL = new RefundEvidence(
            "pay-A", "r2", "A", 701L, money(17), money(14), money(17), RefundType.FULL,
            "SUCCESS", Instant.ofEpochMilli(1700000000456L),
            List.of(new Association("A:full", null, "A:full", null, "MANUAL"),
                    new Association("A", null, null, null, "COMPENSATION"),
                    new Association("9:2", 9L, null, 2, "AFTER_SALE")), "{\"refund\":\"r2\"}");
    private static final RefundEvidence OTHER = new RefundEvidence(
            "pay-B", "r3", "B", 702L, money(23), money(5), money(5), RefundType.PARTIAL,
            "SUCCESS", Instant.ofEpochMilli(1700000000789L),
            List.of(new Association("B:first", null, "B:first", null, "MANUAL")), "{\"refund\":\"r3\"}");

    private static BigDecimal money(int amount) {
        return BigDecimal.valueOf(amount).setScale(2);
    }

    private final PageJdbc jdbc = new PageJdbc();
    private final RefundLedger ledger = new RefundLedger(jdbc, null, null, "", false, "", "");

    @Test
    void nextRefundTriggersCursorAfterAllLinksOfLastIncludedRefund() {
        jdbc.add(5_000_000_011L, PARTIAL);
        jdbc.add(5_000_000_079L, FULL);
        jdbc.add(5_000_000_103L, OTHER);
        var first = ledger.page(null, 0, 2);
        assertArrayEquals(new Object[]{0L, 3}, jdbc.args);
        assertEquals(new RefundPage(List.of(PARTIAL, FULL), "5000000079"), first);

        jdbc.add(5_000_000_103L, OTHER);
        var next = ledger.page(null, Long.parseLong(first.nextCursor()), 2);
        assertArrayEquals(new Object[]{5_000_000_079L, 3}, jdbc.args);
        assertEquals(new RefundPage(List.of(OTHER), null), next);
    }

    @Test
    void orderPagesKeepAllPartialRefundLinksAndExactCursorBeyondDoublePrecision() {
        var partial = new RefundEvidence(
                "pay-A", "r1", "A", 701L, money(17), money(3), money(3), RefundType.PARTIAL,
                "SUCCESS", Instant.ofEpochMilli(1700000000123L),
                List.of(new Association("A:first", null, "A:first", null, "MANUAL"),
                        new Association("8:1", 8L, null, 1, "AFTER_SALE")), PARTIAL.originalMessage());
        jdbc.add(9_007_199_254_740_993L, partial);
        jdbc.add(9_007_199_254_740_995L, FULL);
        var first = ledger.page("A", 0L, 1);
        assertArrayEquals(new Object[]{0L, "A", 2}, jdbc.args);
        assertEquals(new RefundPage(List.of(partial), "9007199254740993"), first);

        jdbc.add(9_007_199_254_740_995L, FULL);
        var next = ledger.page("A", Long.parseLong(first.nextCursor()), 1);
        assertArrayEquals(new Object[]{9_007_199_254_740_993L, "A", 2}, jdbc.args);
        assertEquals(new RefundPage(List.of(FULL), null), next);
    }

    @Test
    void exactlyFullOrderPageHasNoCursorDespiteExtraLinks() {
        jdbc.add(5_000_000_011L, PARTIAL);
        jdbc.add(5_000_000_079L, FULL);
        assertEquals(new RefundPage(List.of(PARTIAL, FULL), null), ledger.page("A", 7, 2));
        assertArrayEquals(new Object[]{7L, "A", 3}, jdbc.args);
    }

    @Test
    void emptyPageDoesNotEchoCursor() {
        assertEquals(new RefundPage(List.of(), null), ledger.page(null, 5_000_000_103L, 10));
        assertArrayEquals(new Object[]{5_000_000_103L, 11}, jdbc.args);
    }

    // Supply the ordered join rows for one query. SQL filtering and ordering belong to the MySQL tests.
    private static class PageJdbc extends JdbcTemplate {
        private record Row(long id, RefundEvidence fact, Association link) {}

        private final List<Row> rows = new ArrayList<>();
        private Object[] args;
        private Row row;

        @Override
        public <T> T queryForObject(String sql, Class<T> type) {
            return type.cast(0);
        }

        void add(long id, RefundEvidence fact) {
            fact.associations().forEach(link -> rows.add(new Row(id, fact, link)));
        }

        @Override
        public <T> T query(String sql, ResultSetExtractor<T> extractor, Object... args) {
            this.args = args;
            try {
                ResultSet rs = mock(ResultSet.class);
                var iterator = rows.iterator();
                when(rs.next()).thenAnswer(i -> {
                    row = iterator.hasNext() ? iterator.next() : null;
                    return row != null;
                });
                when(rs.getLong("id")).thenAnswer(i -> row.id());
                when(rs.getString("payment_no")).thenAnswer(i -> row.fact().paymentNo());
                when(rs.getString("refund_no")).thenAnswer(i -> row.fact().refundNo());
                when(rs.getString("order_no")).thenAnswer(i -> row.fact().orderNo());
                when(rs.getLong("user_id")).thenAnswer(i -> row.fact().userId());
                when(rs.getBigDecimal("paid_amount")).thenAnswer(i -> row.fact().paidAmount());
                when(rs.getBigDecimal("refund_amount")).thenAnswer(i -> row.fact().refundAmount());
                when(rs.getBigDecimal("cumulative_amount")).thenAnswer(i -> row.fact().cumulativeRefundAmount());
                when(rs.getString("refund_type")).thenAnswer(i -> row.fact().refundType().name());
                when(rs.getLong("occurred_ms")).thenAnswer(i -> row.fact().occurredAt().toEpochMilli());
                when(rs.getString("original_message")).thenAnswer(i -> row.fact().originalMessage());
                when(rs.getString("request_key")).thenAnswer(i -> row.link().requestKey());
                when(rs.getObject("after_sale_id", Long.class)).thenAnswer(i -> row.link().afterSaleId());
                when(rs.getString("manual_refund_key")).thenAnswer(i -> row.link().manualRefundKey());
                when(rs.getInt("refund_attempt")).thenAnswer(i ->
                        row.link().refundAttempt() == null ? 0 : row.link().refundAttempt());
                when(rs.getString("origin")).thenAnswer(i -> row.link().origin());
                return extractor.extractData(rs);
            } catch (SQLException e) {
                throw new AssertionError(e);
            } finally {
                rows.clear();
            }
        }
    }
}

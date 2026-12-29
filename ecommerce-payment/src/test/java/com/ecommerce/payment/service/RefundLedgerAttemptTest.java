package com.ecommerce.payment.service;

import com.ecommerce.common.dto.AfterSaleRefundRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.mockito.Mockito.*;

class RefundLedgerAttemptTest {
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private RefundLedger ledger;

    @BeforeEach
    void setUp() {
        when(jdbc.queryForObject(anyString(), eq(Integer.class))).thenReturn(0);
        ledger = new RefundLedger(jdbc, null, null, "", false, "", "");
    }

    static Stream<Arguments> attempts() {
        return Stream.of(
                arguments(request(null, 0), "MANUAL", "order-5:manual-42"),
                arguments(request(null, 2), "MANUAL", "order-5:manual-42"),
                arguments(request(9L, 0), "AFTER_SALE", "9"),
                arguments(request(9L, 2), "AFTER_SALE", "9:2"));
    }

    @ParameterizedTest
    @MethodSource("attempts")
    void missingAttemptIsIncomplete(AfterSaleRefundRequest request, String origin, String key) {
        stubRows(origin, key, List.of());
        assertFalse(ledger.completed(request));
        verifyLookup(origin, key);
    }

    @ParameterizedTest
    @MethodSource("attempts")
    void matchingAttemptIsComplete(AfterSaleRefundRequest request, String origin, String key) {
        stubRows(origin, key, List.of(row(request, "FAILED")));
        assertTrue(ledger.completed(request));
        verifyLookup(origin, key);
    }

    static Stream<Arguments> conflicts() {
        var retry = request(9L, 2);
        return Stream.of(
                arguments(retry, "AFTER_SALE", "9:2", "order_no", "other-order"),
                arguments(retry, "AFTER_SALE", "9:2", "user_id", 22L),
                arguments(retry, "AFTER_SALE", "9:2", "after_sale_id", 10L),
                arguments(retry, "AFTER_SALE", "9:2", "after_sale_id", null),
                arguments(retry, "AFTER_SALE", "9:2", "refund_attempt", 1),
                arguments(request(null, 0), "MANUAL", "order-5:manual-42", "after_sale_id", 9L),
                arguments(request(9L, 0), "AFTER_SALE", "9", "refund_attempt", null));
    }

    @ParameterizedTest
    @MethodSource("conflicts")
    void rejectsSingleAssociationMismatch(AfterSaleRefundRequest request, String origin, String key,
                                          String column, Object value) {
        var conflicting = row(request, "SUCCESS");
        conflicting.put(column, value);
        stubRows(origin, key, List.of(conflicting));
        assertConflict(request);
        verifyLookup(origin, key);
    }

    @Test
    void acceptsMatchingAssociationsAcrossStatuses() {
        var request = request(9L, 2);
        stubRows("AFTER_SALE", "9:2", List.of(row(request, "FAILED"), row(request, "SUCCESS")));
        assertTrue(ledger.completed(request));
        verifyLookup("AFTER_SALE", "9:2");
    }

    @Test
    void rejectsConflictAfterMatchingRow() {
        var request = request(9L, 2);
        var conflicting = row(request, "SUCCESS");
        conflicting.put("user_id", 22L);
        stubRows("AFTER_SALE", "9:2", List.of(row(request, "FAILED"), conflicting));
        assertConflict(request);
        verifyLookup("AFTER_SALE", "9:2");
    }

    private void assertConflict(AfterSaleRefundRequest request) {
        var error = assertThrows(IllegalStateException.class, () -> ledger.completed(request));
        assertEquals("Conflicting refund association", error.getMessage());
    }

    private void stubRows(String origin, String key, List<Map<String, Object>> rows) {
        when(jdbc.queryForList(anyString(), eq(origin), eq(key))).thenReturn(rows);
    }

    private void verifyLookup(String origin, String key) {
        verify(jdbc).queryForList(matches("(?is)^\\s*select\\s+.+?\\s+from\\s+checkout_refund_attempt"
                + "\\s+where\\s+origin\\s*=\\s*\\?\\s*and\\s+request_key\\s*=\\s*\\?\\s*;?\\s*$"),
                eq(origin), eq(key));
    }

    private static AfterSaleRefundRequest request(Long afterSaleId, int attempt) {
        return new AfterSaleRefundRequest(afterSaleId, 5L, "order-5", 21L, "refund", attempt,
                BigDecimal.TEN, afterSaleId == null ? "order-5:manual-42" : null);
    }

    private static Map<String, Object> row(AfterSaleRefundRequest request, String status) {
        var row = new HashMap<String, Object>();
        row.put("order_no", request.orderNo());
        row.put("user_id", request.userId());
        row.put("after_sale_id", request.afterSaleId());
        row.put("refund_attempt", request.refundAttempt());
        row.put("refund_status", status);
        return row;
    }
}

package com.ecommerce.payment.service;

import com.ecommerce.common.dto.OrderRefundedMessage;
import com.ecommerce.common.outbox.OutboxPayloadSerializer;
import com.ecommerce.payment.entity.Payment;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.InOrder;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.mockito.Mockito.*;

class RefundLedgerRecordTest {
    private static final String EVIDENCE_LOCK =
            "select * from checkout_refund_evidence where refund_no=? for update";
    private static final String ATTEMPT_LOCK =
            "select * from checkout_refund_attempt where origin=? and request_key=? and refund_status=? for update";

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final OutboxPayloadSerializer serializer = mock(OutboxPayloadSerializer.class);
    private final Payment payment = new Payment();
    private final OrderRefundedMessage event = new OrderRefundedMessage(
            "R1", "O1", 101L, new BigDecimal("12.00"), "PARTIAL", "SUCCESS",
            LocalDateTime.of(2025, 1, 2, 12, 0), "event-key", 202L, null, 3,
            new BigDecimal("45.00"), null);
    private final Map<String, Object> evidence = new HashMap<>(Map.of(
            "payment_no", "P1", "order_no", "O1", "user_id", 101L, "refund_type", "PARTIAL",
            "paid_amount", new BigDecimal("100"), "refund_amount", new BigDecimal("12"),
            "cumulative_amount", new BigDecimal("45")));
    private final Map<String, Object> attempt = new HashMap<>(Map.of(
            "order_no", "O1", "user_id", 101L, "refund_no", "R1", "refund_attempt", 3, "after_sale_id", 202L));

    private RefundLedger enabledLedger() {
        payment.setPaymentNo("P1");
        payment.setAmount(new BigDecimal("100.00"));
        when(jdbc.queryForObject(anyString(), eq(Integer.class))).thenReturn(3);
        when(jdbc.queryForList(anyString(), eq(Boolean.class))).thenReturn(List.of(true));
        var ledger = new RefundLedger(jdbc, serializer, null, "a".repeat(32), true,
                "b".repeat(32), "c".repeat(32));
        clearInvocations(jdbc);
        when(serializer.toJson(event)).thenReturn("json");
        when(jdbc.queryForMap(sql(EVIDENCE_LOCK), eq("R1"))).thenReturn(evidence);
        when(jdbc.queryForMap(sql(ATTEMPT_LOCK), eq("AFTER_SALE"), eq("request"), eq(event.getRefundStatus())))
                .thenReturn(attempt);
        return ledger;
    }

    private static String compact(String sql) {
        return sql.replaceAll("\\s+", "").toLowerCase(Locale.ROOT);
    }

    private static String sql(String expected) {
        return argThat(actual -> actual != null && compact(actual).equals(compact(expected)));
    }

    private static String insert(String table) {
        return argThat(actual -> actual != null && compact(actual).startsWith("insertinto" + table + "("));
    }

    private void verifyAccess(boolean expectEvidence, boolean expectAttempt) {
        InOrder calls = inOrder(serializer, jdbc);
        calls.verify(serializer).toJson(same(event));
        if (expectEvidence) {
            long occurred = event.getOccurredAt().atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
            calls.verify(jdbc).update(insert("checkout_refund_evidence"), eq("R1"), eq("P1"), eq("O1"),
                    eq(101L), eq(payment.getAmount()), eq(event.getRefundAmount()),
                    eq(event.getCumulativeRefundAmount()), eq("PARTIAL"), eq(occurred), eq("json"));
            calls.verify(jdbc).queryForMap(sql(EVIDENCE_LOCK), eq("R1"));
        }
        if (expectAttempt) {
            calls.verify(jdbc).update(insert("checkout_refund_attempt"), eq("O1"), eq(101L), eq("request"),
                    eq("AFTER_SALE"), eq(event.getAfterSaleId()), isNull(), eq(event.getRefundAttempt()),
                    eq(event.getRefundStatus()), eq(event.getRefundNo()), eq("json"));
            calls.verify(jdbc).queryForMap(sql(ATTEMPT_LOCK), eq("AFTER_SALE"), eq("request"),
                    eq(event.getRefundStatus()));
        }
        verifyNoMoreInteractions(serializer, jdbc);
    }

    @Test
    void successAcceptsDifferentAmountScalesBeforeRecordingAttempt() {
        enabledLedger().record(payment, "request", "AFTER_SALE", event);
        verifyAccess(true, true);
    }

    static Stream<Arguments> evidenceConflicts() {
        return Stream.of(arguments("payment_no", "P2"), arguments("order_no", "O2"),
                arguments("user_id", 102L), arguments("refund_type", "FULL"),
                arguments("paid_amount", new BigDecimal("100.01")),
                arguments("refund_amount", new BigDecimal("12.01")),
                arguments("cumulative_amount", new BigDecimal("45.01")));
    }

    @ParameterizedTest
    @MethodSource("evidenceConflicts")
    void evidenceConflictStopsBeforeAttempt(String column, Object value) {
        evidence.put(column, value);
        var ledger = enabledLedger();
        var error = assertThrows(IllegalStateException.class,
                () -> ledger.record(payment, "request", "AFTER_SALE", event));
        assertEquals("Conflicting refund evidence", error.getMessage());
        verifyAccess(true, false);
    }

    private void clearNullableFields() {
        event.setRefundNo(null);
        event.setRefundAttempt(null);
        event.setAfterSaleId(null);
        attempt.put("refund_no", null);
        attempt.put("refund_attempt", null);
        attempt.put("after_sale_id", null);
    }

    @Test
    void failureAcceptsMatchingAttemptWithoutEvidence() {
        event.setRefundStatus("FAILED");
        enabledLedger().record(payment, "request", "AFTER_SALE", event);
        verifyAccess(false, true);
    }

    @Test
    void failureAcceptsMatchingNullsWithoutEvidence() {
        event.setRefundStatus("FAILED");
        clearNullableFields();
        enabledLedger().record(payment, "request", "AFTER_SALE", event);
        verifyAccess(false, true);
    }

    static Stream<Arguments> attemptConflicts() {
        return Stream.of(arguments("order_no", "O2", false), arguments("user_id", 102L, false),
                arguments("refund_no", "R2", false), arguments("refund_attempt", 4, false),
                arguments("after_sale_id", 203L, false),
                arguments("refund_no", null, false), arguments("refund_attempt", null, false),
                arguments("after_sale_id", null, false),
                arguments("refund_no", "R1", true), arguments("refund_attempt", 3, true),
                arguments("after_sale_id", 202L, true));
    }

    @ParameterizedTest
    @MethodSource("attemptConflicts")
    void failureRejectsConflictingAttempt(String column, Object value, boolean nullEventFields) {
        event.setRefundStatus("FAILED");
        if (nullEventFields) clearNullableFields();
        attempt.put(column, value);
        var ledger = enabledLedger();
        var error = assertThrows(IllegalStateException.class,
                () -> ledger.record(payment, "request", "AFTER_SALE", event));
        assertEquals("Conflicting refund request", error.getMessage());
        verifyAccess(false, true);
    }

    @Test
    void disabledSkipsSerializationAndStorageAfterStartup() {
        when(jdbc.queryForObject(anyString(), eq(Integer.class))).thenReturn(0);
        var ledger = new RefundLedger(jdbc, serializer, null, "", false, "", "");
        clearInvocations(jdbc);
        ledger.record(payment, "request", "AFTER_SALE", event);
        verifyNoInteractions(serializer, jdbc);
    }
}

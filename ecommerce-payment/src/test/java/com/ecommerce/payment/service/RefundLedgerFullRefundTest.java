package com.ecommerce.payment.service;

import com.ecommerce.common.outbox.OutboxPayloadSerializer;
import com.ecommerce.payment.client.CheckoutSourceClient;
import com.ecommerce.payment.entity.Payment;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RefundLedgerFullRefundTest {
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final Payment payment = new Payment();

    private RefundLedger ledger(boolean enabled) {
        payment.setOrderNo("order-17");
        payment.setPaymentNo("payment-42");
        when(jdbc.queryForObject(anyString(), eq(Integer.class))).thenReturn(enabled ? 3 : 0);
        if (enabled) {
            when(jdbc.queryForList(anyString(), eq(Boolean.class))).thenReturn(List.of(true));
        }
        var ledger = new RefundLedger(jdbc, mock(OutboxPayloadSerializer.class), mock(CheckoutSourceClient.class),
                enabled ? "s".repeat(32) : "", enabled,
                enabled ? "o".repeat(32) : "", enabled ? "m".repeat(32) : "");
        clearInvocations(jdbc);
        return ledger;
    }

    private RefundLedger withFacts(String... numbers) {
        var ledger = ledger(true);
        when(jdbc.queryForList(anyString(), eq(String.class), eq("order-17"), eq("payment-42")))
                .thenReturn(List.of(numbers));
        return ledger;
    }

    private void verifyFullRefundQuery() {
        var sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc).queryForList(sql.capture(), eq(String.class), eq("order-17"), eq("payment-42"));
        assertEquals("SELECT refund_no FROM checkout_refund_evidence "
                + "WHERE order_no=? AND payment_no=? AND refund_type='FULL'",
                sql.getValue().strip().replaceAll("\\s+", " "));
        verifyNoMoreInteractions(jdbc);
    }

    @Test
    void disabledSkipsLookup() {
        assertNull(ledger(false).fullRefundNo(payment));
        verifyNoInteractions(jdbc);
    }

    @Test
    void noFactsReturnsNull() {
        assertNull(withFacts().fullRefundNo(payment));
        verifyFullRefundQuery();
    }

    @Test
    void singleFactReturnsRefundNumber() {
        assertEquals("refund-83", withFacts("refund-83").fullRefundNo(payment));
        verifyFullRefundQuery();
    }

    @Test
    void multipleFactsAreRejected() {
        var ledger = withFacts("refund-83", "refund-84");
        var error = assertThrowsExactly(IllegalStateException.class, () -> ledger.fullRefundNo(payment));
        assertEquals("Multiple full refund facts", error.getMessage());
        verifyFullRefundQuery();
    }
}

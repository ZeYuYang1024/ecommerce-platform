package com.ecommerce.payment.service;

import com.ecommerce.common.checkout.CheckoutV2.Decision;
import com.ecommerce.common.checkout.CheckoutV2.Origin;
import com.ecommerce.common.checkout.CheckoutV2.Phase;
import com.ecommerce.common.checkout.CheckoutV2.Source;
import com.ecommerce.common.outbox.OutboxPayloadSerializer;
import com.ecommerce.common.result.Result;
import com.ecommerce.payment.client.CheckoutSourceClient;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RefundLedgerSourceTest {
    private static final String ORDER = "order-123";
    private static final long BUYER = 1234L;
    private static final String SOURCE_TOKEN = "A1".repeat(16);

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final CheckoutSourceClient client = mock(CheckoutSourceClient.class);
    private final OutboxPayloadSerializer serializer = mock(OutboxPayloadSerializer.class);

    private RefundLedger enabledLedger() {
        when(jdbc.queryForObject(anyString(), eq(Integer.class))).thenReturn(3);
        when(jdbc.queryForList(anyString(), eq(Boolean.class))).thenReturn(List.of(true));
        return new RefundLedger(jdbc, serializer, client, SOURCE_TOKEN, true,
                "B2".repeat(16), "C3".repeat(16));
    }

    private static Source source(String order, Origin origin, Phase phase, Decision decision) {
        return new Source(order, BUYER, origin, phase, origin == Origin.LEGACY ? "generation" : null,
                origin == Origin.V2 ? "intent" : null, decision, decision == null ? null : 1L,
                Map.of(), null, 0);
    }

    private static Source committed(String order) {
        return source(order, Origin.V2, Phase.ACCEPTED, Decision.COMMIT);
    }

    private void verifyLookup() {
        verify(client, only()).source(ORDER, SOURCE_TOKEN);
    }

    private void assertRejected(Result<Source> reply, Long buyer) {
        var ledger = enabledLedger();
        when(client.source(ORDER, SOURCE_TOKEN)).thenReturn(reply);
        var error = assertThrows(IllegalStateException.class, () -> ledger.verify(ORDER, buyer));
        assertEquals("Unverified checkout source", error.getMessage());
        verifyLookup();
    }

    @Test
    void disabledLedgerSkipsLookup() {
        when(jdbc.queryForObject(anyString(), eq(Integer.class))).thenReturn(0);
        var ledger = new RefundLedger(jdbc, serializer, client, "", false, "", "");
        assertNull(ledger.verify(ORDER, BUYER));
        verifyNoInteractions(client);
    }

    @ParameterizedTest
    @CsvSource({
            "V2, ACCEPTED, COMMIT",
            "LEGACY, CREATED,",
            "SECKILL, CREATED,",
            "HISTORICAL, CREATED,"
    })
    void returnsVerifiedSource(Origin origin, Phase phase, Decision decision) {
        var ledger = enabledLedger();
        var expected = source(ORDER, origin, phase, decision);
        when(client.source(ORDER, SOURCE_TOKEN)).thenReturn(Result.ok(expected));
        assertSame(expected, ledger.verify(ORDER, BUYER));
        verifyLookup();
    }

    @Test
    void compensationAllowsMissingBuyer() {
        var ledger = enabledLedger();
        var expected = committed(ORDER);
        when(client.source(ORDER, SOURCE_TOKEN)).thenReturn(Result.ok(expected));
        assertSame(expected, ledger.verify(ORDER, null));
        verifyLookup();
    }

    @ParameterizedTest
    @CsvSource({
            "V2, REGISTERED,",
            "V2, ACCEPTED, OPEN",
            "V2, ACCEPTED, ABORT",
            "V2, CLOSED, ABORT",
            "LEGACY, LEGACY_READY,",
            "LEGACY, FAILED,"
    })
    void rejectsUnconfirmedSource(Origin origin, Phase phase, Decision decision) {
        assertRejected(Result.ok(source(ORDER, origin, phase, decision)), BUYER);
    }

    @Test
    void compensationStillRequiresCommit() {
        assertRejected(Result.ok(source(ORDER, Origin.V2, Phase.ACCEPTED, Decision.OPEN)), null);
    }

    @Test
    void rejectsNullResponse() {
        assertRejected(null, BUYER);
    }

    @Test
    void rejectsNon200WithValidData() {
        var reply = Result.ok(committed(ORDER));
        reply.setCode(201);
        assertRejected(reply, BUYER);
    }

    @Test
    void rejectsSuccessWithoutData() {
        assertRejected(Result.ok(), BUYER);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(longs = BUYER)
    void rejectsWrongOrderEvenForCompensation(Long buyer) {
        assertRejected(Result.ok(committed("other-order")), buyer);
    }

    @Test
    void rejectsWrongBuyer() {
        assertRejected(Result.ok(committed(ORDER)), BUYER + 1);
    }

    @Test
    void propagatesClientFailure() {
        var ledger = enabledLedger();
        var failure = new RuntimeException("Source lookup failed");
        when(client.source(ORDER, SOURCE_TOKEN)).thenThrow(failure);
        assertSame(failure, assertThrows(RuntimeException.class, () -> ledger.verify(ORDER, BUYER)));
        verifyLookup();
    }
}

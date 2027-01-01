package com.ecommerce.order.service;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.*;

class RefundScanTest {
    private static final String SQL =
            "select order_no from checkout_outcome where order_no>? order by order_no limit 50";
    private static final List<String> FIRST =
            IntStream.rangeClosed(1, 50).mapToObj(i -> "O%02d".formatted(i)).toList();

    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final RefundRecovery recovery = spy(new RefundRecovery(db, null, null, null));

    RefundScanTest() {
        doNothing().when(recovery).reconcile(anyString());
    }

    @Test
    void wrapsAfterShortPage() {
        scanCycle(List.of("O51"));
    }

    @Test
    void wrapsAfterEmptyPage() {
        scanCycle(List.of());
    }

    @Test
    void continuesPastFailuresAndRetriesBothOrdersOnWrap() {
        for (String order : List.of("O25", "O50")) {
            doThrow(new RuntimeException()).doNothing().when(recovery).reconcile(order);
        }
        scanCycle(List.of());
    }

    private void scanCycle(List<String> next) {
        when(db.queryForList(SQL, String.class, "")).thenReturn(FIRST);
        when(db.queryForList(SQL, String.class, "O50")).thenReturn(next);
        verifyScan("", FIRST);
        verifyScan("O50", next);
        verifyScan("", FIRST);
    }

    private void verifyScan(String cursor, List<String> orders) {
        clearInvocations(db, recovery);
        recovery.scan();

        verify(db).queryForList(SQL, String.class, cursor);
        verifyNoMoreInteractions(db);
        var attempted = ArgumentCaptor.forClass(String.class);
        verify(recovery, times(orders.size())).reconcile(attempted.capture());
        assertEquals(orders, attempted.getAllValues());
    }
}

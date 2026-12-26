package com.ecommerce.order.lifecycle;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.ecommerce.order.lifecycle.policy.OrderPaymentWindow;

import org.junit.jupiter.api.Test;
import org.springframework.scheduling.annotation.Scheduled;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;

class OrderLifecycleTest {
    @Test
    void paymentWindowIsInclusiveAtDeadlineAndUnspecifiedCreationTimeNeverExpires() {
        var window = new OrderPaymentWindow(Duration.ofMinutes(30));
        var created = LocalDateTime.of(2025, 4, 1, 5, 0);
        var deadline = LocalDateTime.of(2025, 4, 1, 5, 30);

        assertThat(window.expiresAt(created)).isEqualTo(deadline);
        assertThat(window.expiryCutoff(deadline)).isEqualTo(created);
        assertThat(window.hasExpired(created, deadline.minusNanos(1))).isFalse();
        assertThat(window.hasExpired(created, deadline)).isTrue();
        assertThat(window.hasExpired(created, deadline.plusNanos(1))).isTrue();
        assertThat(window.expiresAt(null)).isNull();
        assertThat(window.hasExpired(null, deadline)).isFalse();
    }

    @Test
    void expiryJobKeepsItsDefaultDelayBatchSizeAndPerItemFailureBoundary() throws Exception {
        var orders = mock(OrderLifecycle.Expiry.class);
        when(orders.findDue(200)).thenReturn(List.of(123L, 321L));
        doThrow(new IllegalStateException("fixture expiry failure")).when(orders).expire(123L);

        var job = new OrderExpiryJob(orders);
        var schedule =
                job.getClass().getMethod("closeExpiredOrders").getAnnotation(Scheduled.class);
        assertThat(schedule.fixedDelayString()).isEqualTo("${order.expiry-scan-ms:30000}");
        job.closeExpiredOrders();

        var sequence = inOrder(orders);
        sequence.verify(orders).findDue(200);
        sequence.verify(orders).expire(123L);
        sequence.verify(orders).expire(321L);
        sequence.verifyNoMoreInteractions();
    }
}

package com.ecommerce.order.outboxoperations;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ecommerce.common.outbox.OutboxQuery;
import com.ecommerce.common.outbox.OutboxService;
import com.ecommerce.common.outbox.OutboxSummary;
import com.ecommerce.order.dto.response.OutboxMessageVO;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.List;

@ExtendWith(MockitoExtension.class)
class OrderOutboxOperationsTest {
    @Mock private OutboxService outboxService;
    private OrderOutboxOperations operations;

    @BeforeEach
    void setUp() {
        operations = new OrderOutboxOperationsImpl(outboxService);
    }

    @Test
    void shouldListOrderOutboxMessagesFromSharedOutbox() {
        Page<com.ecommerce.common.outbox.OutboxMessage> page = new Page<>(1, 10, 1);
        com.ecommerce.common.outbox.OutboxMessage message =
                new com.ecommerce.common.outbox.OutboxMessage();
        message.setId(1001L);
        message.setAggregateId("ORD-1");
        message.setTopic("order-created");
        message.setStatus(3);
        message.setRetryCount(2);
        message.setCreatedAt(LocalDateTime.of(2026, 5, 28, 13, 0));
        page.setRecords(List.of(message));
        when(outboxService.queryMessages(any(OutboxQuery.class), eq(1), eq(10))).thenReturn(page);

        Page<OutboxMessageVO> result =
                operations.messages(
                        new OrderOutboxOperations.Filter("order-created", 3, "ORD-1"), 1, 10);

        assertThat(result.getRecords()).hasSize(1);
        assertThat(result.getRecords().getFirst().getTopic()).isEqualTo("order-created");
        verify(outboxService)
                .queryMessages(
                        argThat(
                                query ->
                                        "order".equals(query.getAggregateType())
                                                && "order-created".equals(query.getTopic())
                                                && Integer.valueOf(3).equals(query.getStatus())
                                                && "ORD-1".equals(query.getAggregateId())),
                        eq(1),
                        eq(10));
    }

    @Test
    void shouldRetryOrderOutboxMessage() {
        when(outboxService.retryMessage(1001L)).thenReturn(true);

        int affected = operations.retryOne(1001L);

        assertThat(affected).isEqualTo(1);
        verify(outboxService).retryMessage(1001L);
    }

    @Test
    void shouldReturnZeroWhenOrderOutboxMessageRetryDidNothing() {
        when(outboxService.retryMessage(1002L)).thenReturn(false);

        int affected = operations.retryOne(1002L);

        assertThat(affected).isZero();
        verify(outboxService).retryMessage(1002L);
    }

    @Test
    void shouldRetryOrderOutboxBatch() {
        when(outboxService.retryBatch(any(OutboxQuery.class), eq(20))).thenReturn(2);

        int affected =
                operations.retryBatch(
                        new OrderOutboxOperations.Filter("order-created", 3, "ORD-2"), 20);

        assertThat(affected).isEqualTo(2);
        verify(outboxService)
                .retryBatch(
                        argThat(
                                query ->
                                        "order".equals(query.getAggregateType())
                                                && "order-created".equals(query.getTopic())
                                                && Integer.valueOf(3).equals(query.getStatus())
                                                && "ORD-2".equals(query.getAggregateId())),
                        eq(20));
    }

    @Test
    void shouldReturnOrderOutboxSummary() {
        when(outboxService.summarize(any(OutboxQuery.class)))
                .thenReturn(new OutboxSummary(1, 0, 2, 3));

        OutboxSummary summary =
                operations.summary(new OrderOutboxOperations.Filter("order-created", 3, "ORD-3"));

        assertThat(summary.getPendingCount()).isEqualTo(1);
        assertThat(summary.getFailedCount()).isEqualTo(3);
        verify(outboxService)
                .summarize(
                        argThat(
                                query ->
                                        "order".equals(query.getAggregateType())
                                                && "order-created".equals(query.getTopic())
                                                && Integer.valueOf(3).equals(query.getStatus())
                                                && "ORD-3".equals(query.getAggregateId())));
    }
}

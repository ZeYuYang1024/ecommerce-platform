package com.ecommerce.warehouse.outbox;

import com.ecommerce.common.dto.WarehouseStockChangedMessage;
import com.ecommerce.common.outbox.OutboxLease;
import com.ecommerce.common.outbox.OutboxMessage;
import com.ecommerce.common.outbox.OutboxService;
import org.apache.rocketmq.client.producer.SendResult;
import org.apache.rocketmq.client.producer.SendStatus;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.json.JsonMapper;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class WarehouseStockEventPublisherTest {
    private static final String TOPIC = "warehouse-stock-changed";
    private static final String STOCK_JSON = """
            {
              "skuId": 200, "warehouseId": 1,
              "physicalQty": 43, "availableQty": 35, "lockedQty": 8,
              "changeType": "ADJUST", "changeQty": -7,
              "transactionId": "TX-123", "idempotencyKey": "COUNT-100",
              "occurredAt": "2026-01-02 03:04:05"
            }
            """;
    private static final OutboxLease STOCK_LEASE = new OutboxLease(12L, LocalDateTime.of(2026, 1, 2, 3, 6), 2);

    @Mock
    private OutboxService outbox;
    @Mock
    private RocketMQTemplate rocketMQ;

    @Test
    void shouldCompleteOnlyTheAcknowledgedStockLease() {
        when(outbox.markSent(STOCK_LEASE)).thenReturn(true);

        publish(SendStatus.SEND_OK, candidate(STOCK_LEASE, STOCK_JSON));

        verify(outbox).markSent(STOCK_LEASE);
        verifyNoMoreInteractions(outbox, rocketMQ);
    }

    @Test
    void shouldFailOnlyTheUnconfirmedStockLease() {
        String reason = "RocketMQ send unconfirmed: FLUSH_DISK_TIMEOUT";
        when(outbox.markFailed(STOCK_LEASE, reason)).thenReturn(true);

        publish(SendStatus.FLUSH_DISK_TIMEOUT, candidate(STOCK_LEASE, STOCK_JSON));

        verify(outbox).markFailed(STOCK_LEASE, reason);
        verifyNoMoreInteractions(outbox, rocketMQ);
    }

    @Test
    void shouldFailMalformedJsonAndSendOnlyTheNextStockEvent() {
        OutboxLease badLease = new OutboxLease(11L, LocalDateTime.of(2026, 1, 2, 3, 5), 1);
        when(outbox.markFailed(eq(badLease), anyString())).thenReturn(true);
        when(outbox.markSent(STOCK_LEASE)).thenReturn(true);

        publish(SendStatus.SEND_OK, candidate(badLease, "{"), candidate(STOCK_LEASE, STOCK_JSON));

        verify(outbox).markFailed(eq(badLease), anyString());
        verify(outbox).markSent(STOCK_LEASE);
        verifyNoMoreInteractions(outbox, rocketMQ);
    }

    private OutboxMessage candidate(OutboxLease lease, String json) {
        OutboxMessage message = new OutboxMessage();
        message.setId(lease.messageId());
        message.setTopic(TOPIC);
        message.setPayloadJson(json);
        when(outbox.markSending(message)).thenReturn(Optional.of(lease));
        return message;
    }

    private void publish(SendStatus status, OutboxMessage... batch) {
        when(outbox.loadPendingBatch(50)).thenReturn(List.of(batch));
        SendResult result = new SendResult();
        result.setSendStatus(status);
        when(rocketMQ.syncSend(eq(TOPIC), any(WarehouseStockChangedMessage.class))).thenReturn(result);

        new WarehouseOutboxPublisher(outbox, rocketMQ, JsonMapper.builder().build(), 50).publishPending();

        verify(outbox).loadPendingBatch(50);
        for (OutboxMessage message : batch) {
            verify(outbox).markSending(message);
        }
        var payload = ArgumentCaptor.forClass(WarehouseStockChangedMessage.class);
        verify(rocketMQ).syncSend(eq(TOPIC), payload.capture());
        WarehouseStockChangedMessage event = payload.getValue();
        assertThat(event.getSkuId()).isEqualTo(200L);
        assertThat(event.getWarehouseId()).isEqualTo(1L);
        assertThat(event.getPhysicalQty()).isEqualTo(43);
        assertThat(event.getAvailableQty()).isEqualTo(35);
        assertThat(event.getLockedQty()).isEqualTo(8);
        assertThat(event.getChangeType()).isEqualTo("ADJUST");
        assertThat(event.getChangeQty()).isEqualTo(-7);
        assertThat(event.getTransactionId()).isEqualTo("TX-123");
        assertThat(event.getIdempotencyKey()).isEqualTo("COUNT-100");
        assertThat(event.getOccurredAt()).isEqualTo(LocalDateTime.of(2026, 1, 2, 3, 4, 5));
    }
}

package com.ecommerce.inventory.outbox;

import com.ecommerce.common.dto.OrderInventoryMessage;
import com.ecommerce.common.dto.OrderItemMessage;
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
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class InventoryReservedPublisherTest {
    private static final String TOPIC = "order-stock-reserved";
    private static final String PAYLOAD = """
            {
              "orderNo": "ORD-71",
              "transactionId": "TX-82",
              "idempotencyKey": "RESERVE-93",
              "items": [{"skuId": 5000000001, "quantity": 2}, {"skuId": 102, "quantity": 7}]
            }
            """;
    private static final OutboxLease LEASE = new OutboxLease(12L, LocalDateTime.of(2026, 5, 28, 10, 2), 1);

    @Mock
    private OutboxService outbox;
    @Mock
    private RocketMQTemplate mq;

    @Test
    void confirmedReservationCompletesOnlyItsLease() {
        OutboxMessage message = candidate(LEASE, PAYLOAD);

        publish(SendStatus.SEND_OK, message);

        verify(outbox).markSent(same(LEASE));
        verifySingleReservation();
    }

    @Test
    void unconfirmedReservationFailsOnlyItsLeaseWithBrokerStatus() {
        OutboxMessage message = candidate(LEASE, PAYLOAD);

        publish(SendStatus.FLUSH_DISK_TIMEOUT, message);

        verify(outbox).markFailed(same(LEASE), eq("RocketMQ send unconfirmed: FLUSH_DISK_TIMEOUT"));
        verifySingleReservation();
    }

    @Test
    void malformedReservationFailsWithoutSendingAndNextReservationCompletes() {
        OutboxLease malformedLease = new OutboxLease(11L, LEASE.leaseUntil().minusMinutes(1), 3);
        OutboxMessage malformed = candidate(malformedLease, "{");
        OutboxMessage valid = candidate(LEASE, PAYLOAD);

        publish(SendStatus.SEND_OK, malformed, valid);

        ArgumentCaptor<String> reason = ArgumentCaptor.forClass(String.class);
        verify(outbox).markFailed(same(malformedLease), reason.capture());
        assertThat(reason.getValue()).isNotBlank();
        verify(outbox).markSent(same(LEASE));
        verifySingleReservation();
    }

    private OutboxMessage candidate(OutboxLease lease, String json) {
        OutboxMessage message = new OutboxMessage();
        message.setId(lease.messageId());
        message.setTopic(TOPIC);
        message.setPayloadJson(json);
        when(outbox.markSending(same(message))).thenReturn(Optional.of(lease));
        return message;
    }

    private void publish(SendStatus status, OutboxMessage... batch) {
        when(outbox.loadPendingBatch(20)).thenReturn(List.of(batch));
        SendResult result = new SendResult();
        result.setSendStatus(status);
        when(mq.syncSend(eq(TOPIC), any(Object.class))).thenReturn(result);

        new InventoryOutboxPublisher(outbox, mq, JsonMapper.builder().build(), 20).publishPendingMessages();

        verify(outbox).loadPendingBatch(20);
        for (OutboxMessage message : batch) {
            verify(outbox).markSending(same(message));
        }
    }

    private void verifySingleReservation() {
        ArgumentCaptor<Object> payload = ArgumentCaptor.forClass(Object.class);
        verify(mq).syncSend(eq(TOPIC), payload.capture());
        verifyNoMoreInteractions(mq, outbox);

        assertThat(payload.getValue()).isExactlyInstanceOf(OrderInventoryMessage.class);
        OrderInventoryMessage reservation = (OrderInventoryMessage) payload.getValue();
        assertThat(reservation.getOrderNo()).isEqualTo("ORD-71");
        assertThat(reservation.getTransactionId()).isEqualTo("TX-82");
        assertThat(reservation.getIdempotencyKey()).isEqualTo("RESERVE-93");
        assertThat(reservation.getItems()).containsExactly(
                new OrderItemMessage(5000000001L, 2), new OrderItemMessage(102L, 7));
    }
}

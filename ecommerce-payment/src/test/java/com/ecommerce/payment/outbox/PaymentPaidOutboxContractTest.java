package com.ecommerce.payment.outbox;

import com.ecommerce.common.dto.OrderPaidMessage;
import com.ecommerce.common.outbox.OutboxLease;
import com.ecommerce.common.outbox.OutboxMessage;
import com.ecommerce.common.outbox.OutboxService;
import org.apache.rocketmq.client.producer.SendResult;
import org.apache.rocketmq.client.producer.SendStatus;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import tools.jackson.databind.json.JsonMapper;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

class PaymentPaidOutboxContractTest {

    @Test
    void shouldReplayPaidEventWithTransactionAndIdempotencyKey() {
        OrderPaidMessage paid = replay("""
                {"orderNo":"ORD-1","status":1,"paidAt":"2026-05-28 10:03:17",
                 "transactionId":"1987654321098765432","idempotencyKey":"payment-paid:ORD-1","errorMessage":null}
                """);

        assertThat(paid.getTransactionId()).isEqualTo("1987654321098765432");
        assertThat(paid.getIdempotencyKey()).as("idempotencyKey").isEqualTo("payment-paid:ORD-1");
        assertThat(paid.getErrorMessage()).isNull();
    }

    @Test
    void shouldReplayThreeFieldPaidEventWithMissingFieldsLeftNull() {
        OrderPaidMessage paid = replay("""
                {"orderNo":"ORD-1","status":1,"paidAt":"2026-05-28 10:03:17"}
                """);

        assertThat(paid.getTransactionId()).isNull();
        assertThat(paid.getIdempotencyKey()).isNull();
        assertThat(paid.getErrorMessage()).isNull();
    }

    private OrderPaidMessage replay(String json) {
        OutboxService outbox = mock(OutboxService.class);
        RocketMQTemplate mq = mock(RocketMQTemplate.class);
        OutboxMessage row = new OutboxMessage();
        row.setId(10L);
        row.setAggregateId("ORD-1");
        row.setTopic("order-paid");
        row.setPayloadJson(json);
        OutboxLease lease = new OutboxLease(row.getId(), LocalDateTime.of(2026, 5, 28, 10, 5), 0);
        when(outbox.loadPendingBatch(20)).thenReturn(List.of(row));
        when(outbox.markSending(row)).thenReturn(Optional.of(lease));
        SendResult result = new SendResult();
        result.setSendStatus(SendStatus.SEND_OK);
        when(mq.syncSend(eq("order-paid"), any(OrderPaidMessage.class))).thenReturn(result);
        when(outbox.markSent(same(lease))).thenReturn(true);

        new PaymentOutboxPublisher(outbox, mq, JsonMapper.builder().build(), 20).publishPendingMessages();

        ArgumentCaptor<OrderPaidMessage> payload = ArgumentCaptor.forClass(OrderPaidMessage.class);
        InOrder order = inOrder(outbox, mq);
        order.verify(outbox).loadPendingBatch(20);
        order.verify(outbox).markSending(row);
        order.verify(mq).syncSend(eq("order-paid"), payload.capture());
        order.verify(outbox).markSent(same(lease));
        verifyNoMoreInteractions(mq, outbox);

        OrderPaidMessage paid = payload.getValue();
        assertThat(paid.getOrderNo()).isEqualTo("ORD-1");
        assertThat(paid.getStatus()).isEqualTo(1);
        assertThat(paid.getPaidAt()).isEqualTo(LocalDateTime.of(2026, 5, 28, 10, 3, 17));
        return paid;
    }
}

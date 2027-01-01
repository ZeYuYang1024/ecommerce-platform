package com.ecommerce.payment.outbox;

import com.ecommerce.common.dto.OrderRefundedMessage;
import com.ecommerce.common.outbox.OutboxLease;
import com.ecommerce.common.outbox.OutboxMessage;
import com.ecommerce.common.outbox.OutboxService;
import org.apache.rocketmq.client.producer.SendResult;
import org.apache.rocketmq.client.producer.SendStatus;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.json.JsonMapper;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

class RefundResultPublisherTest {
    private static final String TOPIC = "order-refunded";
    private static final String JSON = """
            {
              "refundNo": "REF-42",
              "orderNo": "ORD-7",
              "userId": 23,
              "refundAmount": 12.50,
              "refundType": "PARTIAL",
              "refundStatus": "FAILED",
              "occurredAt": "2026-06-02 13:04:05",
              "idempotencyKey": "payment-refund:ORD-7:REF-42",
              "afterSaleId": 81,
              "failureReason": "channel timeout",
              "refundAttempt": 3,
              "cumulativeRefundAmount": 47.75,
              "manualRefundKey": "manual-17"
            }
            """;

    private final OutboxService outbox = mock(OutboxService.class);
    private final RocketMQTemplate mq = mock(RocketMQTemplate.class);
    private final OutboxLease lease = new OutboxLease(42L, LocalDateTime.of(2026, 6, 2, 13, 6), 2);

    @Test
    void acknowledgedSendPreservesRefundFieldsAndCompletesLeaseOnce() {
        when(outbox.markSent(lease)).thenReturn(true);

        OrderRefundedMessage result = publish(SendStatus.SEND_OK);

        assertThat(result.getRefundNo()).isEqualTo("REF-42");
        assertThat(result.getOrderNo()).isEqualTo("ORD-7");
        assertThat(result.getUserId()).isEqualTo(23L);
        assertThat(result.getRefundAmount()).isEqualByComparingTo("12.50");
        assertThat(result.getRefundType()).isEqualTo("PARTIAL");
        assertThat(result.getRefundStatus()).isEqualTo("FAILED");
        assertThat(result.getOccurredAt()).isEqualTo(LocalDateTime.of(2026, 6, 2, 13, 4, 5));
        assertThat(result.getIdempotencyKey()).isEqualTo("payment-refund:ORD-7:REF-42");
        assertThat(result.getAfterSaleId()).isEqualTo(81L);
        assertThat(result.getFailureReason()).isEqualTo("channel timeout");
        assertThat(result.getRefundAttempt()).isEqualTo(3);
        assertThat(result.getCumulativeRefundAmount()).isEqualByComparingTo("47.75");
        assertThat(result.getManualRefundKey()).isEqualTo("manual-17");
        verify(outbox).markSent(same(lease));
        verifyNoMoreInteractions(outbox);
    }

    @ParameterizedTest
    @EnumSource(value = SendStatus.class, mode = EnumSource.Mode.EXCLUDE, names = "SEND_OK")
    void unconfirmedSendFailsLeaseOnceWithBrokerStatus(SendStatus status) {
        String reason = "RocketMQ send unconfirmed: " + status;
        when(outbox.markFailed(lease, reason)).thenReturn(true);

        publish(status);

        verify(outbox).markFailed(same(lease), eq(reason));
        verifyNoMoreInteractions(outbox);
    }

    private OrderRefundedMessage publish(SendStatus status) {
        OutboxMessage row = new OutboxMessage();
        row.setId(lease.messageId());
        row.setTopic(TOPIC);
        row.setPayloadJson(JSON);
        when(outbox.loadPendingBatch(20)).thenReturn(List.of(row));
        when(outbox.markSending(row)).thenReturn(Optional.of(lease));
        SendResult response = new SendResult();
        response.setSendStatus(status);
        when(mq.syncSend(eq(TOPIC), any(OrderRefundedMessage.class))).thenReturn(response);

        new PaymentOutboxPublisher(outbox, mq, JsonMapper.builder().build()).publishPendingMessages();

        verify(outbox).loadPendingBatch(20);
        verify(outbox).markSending(row);
        var payload = ArgumentCaptor.forClass(OrderRefundedMessage.class);
        verify(mq).syncSend(eq(TOPIC), payload.capture());
        verifyNoMoreInteractions(mq);
        return payload.getValue();
    }
}

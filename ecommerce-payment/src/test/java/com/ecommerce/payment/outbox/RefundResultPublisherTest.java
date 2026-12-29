package com.ecommerce.payment.outbox;

import com.ecommerce.common.dto.OrderRefundedMessage;
import com.ecommerce.common.outbox.OutboxLease;
import com.ecommerce.common.outbox.OutboxMessage;
import com.ecommerce.common.outbox.OutboxService;
import org.apache.rocketmq.client.producer.SendResult;
import org.apache.rocketmq.client.producer.SendStatus;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RefundResultPublisherTest {
    private static final String TOPIC = "order-refunded";
    private static final OutboxLease LEASE = new OutboxLease(42L, LocalDateTime.of(2026, 6, 3, 12, 5), 2);

    @Mock
    private OutboxService outboxService;
    @Mock
    private RocketMQTemplate rocketMQTemplate;

    @ParameterizedTest
    @EnumSource(value = SendStatus.class, names = {"SEND_OK", "FLUSH_DISK_TIMEOUT"})
    void publishesManualPartialRefundWithDistinctAmountsAndKeys(SendStatus status) {
        OrderRefundedMessage sent = publish("""
                {
                  "refundNo":"REF-1", "orderNo":"ORD-1", "userId":"101",
                  "refundAmount":12.30, "refundType":"PARTIAL", "refundStatus":"SUCCESS",
                  "occurredAt":"2026-06-03 10:15:27", "idempotencyKey":"payment-refund:ORD-1:REF-1",
                  "afterSaleId":null, "failureReason":null, "refundAttempt":3,
                  "cumulativeRefundAmount":32.30, "manualRefundKey":"ORD-1:manual-2"
                }
                """, status);

        assertThat(sent).usingRecursiveComparison().isEqualTo(new OrderRefundedMessage(
                "REF-1", "ORD-1", 101L, new BigDecimal("12.30"), "PARTIAL", "SUCCESS",
                LocalDateTime.of(2026, 6, 3, 10, 15, 27), "payment-refund:ORD-1:REF-1",
                null, null, 3, new BigDecimal("32.30"), "ORD-1:manual-2"));
        assertThat(sent.cumulativeAmount()).isEqualTo(new BigDecimal("32.30"));
    }

    @Test
    void marksAcknowledgedAfterSaleFailureAsSent() {
        OrderRefundedMessage sent = publish("""
                {
                  "refundNo":null, "orderNo":"ORD-2", "userId":"102",
                  "refundAmount":null, "refundType":"FULL", "refundStatus":"FAILED",
                  "occurredAt":"2026-06-03 11:05:31", "idempotencyKey":null,
                  "afterSaleId":"802", "failureReason":"支付状态不支持此次退款", "refundAttempt":2,
                  "cumulativeRefundAmount":null, "manualRefundKey":null
                }
                """, SendStatus.SEND_OK);

        assertThat(sent).usingRecursiveComparison().isEqualTo(new OrderRefundedMessage(
                null, "ORD-2", 102L, null, "FULL", "FAILED",
                LocalDateTime.of(2026, 6, 3, 11, 5, 31), null,
                802L, "支付状态不支持此次退款", 2, null, null));
        assertThat(sent.cumulativeAmount()).isNull();
    }

    @Test
    void fallsBackToCurrentAmountWithoutPopulatingMissingLegacyFields() {
        OrderRefundedMessage sent = publish("""
                {
                  "refundNo":"REF-3", "orderNo":"ORD-3", "userId":"103",
                  "refundAmount":18.75, "refundType":"PARTIAL", "refundStatus":"SUCCESS",
                  "occurredAt":"2026-06-02 09:30:15", "idempotencyKey":"payment-refund:ORD-3:REF-3",
                  "afterSaleId":"803", "failureReason":null, "refundAttempt":1
                }
                """, SendStatus.SEND_OK);

        assertThat(sent).usingRecursiveComparison().isEqualTo(new OrderRefundedMessage(
                "REF-3", "ORD-3", 103L, new BigDecimal("18.75"), "PARTIAL", "SUCCESS",
                LocalDateTime.of(2026, 6, 2, 9, 30, 15), "payment-refund:ORD-3:REF-3",
                803L, null, 1, null, null));
        assertThat(sent.cumulativeAmount()).isEqualTo(new BigDecimal("18.75"));
    }

    private OrderRefundedMessage publish(String json, SendStatus status) {
        OutboxMessage message = new OutboxMessage();
        message.setId(LEASE.messageId());
        message.setTopic(TOPIC);
        message.setPayloadJson(json);
        when(outboxService.loadPendingBatch(20)).thenReturn(List.of(message));
        when(outboxService.markSending(message)).thenReturn(Optional.of(LEASE));
        SendResult result = new SendResult();
        result.setSendStatus(status);
        when(rocketMQTemplate.syncSend(eq(TOPIC), any(OrderRefundedMessage.class))).thenReturn(result);
        String failure = "RocketMQ send unconfirmed: FLUSH_DISK_TIMEOUT";
        if (status == SendStatus.SEND_OK) {
            when(outboxService.markSent(LEASE)).thenReturn(true);
        } else {
            when(outboxService.markFailed(LEASE, failure)).thenReturn(true);
        }

        new PaymentOutboxPublisher(outboxService, rocketMQTemplate, JsonMapper.builder().build())
                .publishPendingMessages();

        ArgumentCaptor<OrderRefundedMessage> payload = ArgumentCaptor.forClass(OrderRefundedMessage.class);
        verify(rocketMQTemplate).syncSend(eq(TOPIC), payload.capture());
        if (status == SendStatus.SEND_OK) {
            verify(outboxService).markSent(same(LEASE));
            verify(outboxService, never()).markFailed(any(), any());
        } else {
            verify(outboxService).markFailed(same(LEASE), eq(failure));
            verify(outboxService, never()).markSent(any());
        }
        return payload.getValue();
    }
}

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
import org.junit.jupiter.params.provider.ValueSource;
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
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.verifyNoMoreInteractions;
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
        OrderRefundedMessage sent = publish(Delivery.valueOf(status.name()), "ORD-1:manual-2", """
                {
                  "refundNo":"REF-1", "orderNo":"ORD-1", "userId":"101",
                  "refundAmount":12.30, "refundType":"PARTIAL", "refundStatus":"SUCCESS",
                  "occurredAt":"2026-06-03 10:15:27", "idempotencyKey":"payment-refund:ORD-1:REF-1",
                  "afterSaleId":null, "failureReason":null, "refundAttempt":0,
                  "cumulativeRefundAmount":32.30, "manualRefundKey":"ORD-1:manual-2"
                }
                """);

        assertThat(sent).usingRecursiveComparison().isEqualTo(new OrderRefundedMessage(
                "REF-1", "ORD-1", 101L, new BigDecimal("12.30"), "PARTIAL", "SUCCESS",
                LocalDateTime.of(2026, 6, 3, 10, 15, 27), "payment-refund:ORD-1:REF-1",
                null, null, 0, new BigDecimal("32.30"), "ORD-1:manual-2"));
        assertThat(sent.cumulativeAmount()).isEqualTo(new BigDecimal("32.30"));
    }

    @Test
    void marksAcknowledgedAfterSaleFailureAsSent() {
        OrderRefundedMessage sent = publish(Delivery.SEND_OK, "802:2", """
                {
                  "refundNo":null, "orderNo":"ORD-2", "userId":"102",
                  "refundAmount":null, "refundType":"FULL", "refundStatus":"FAILED",
                  "occurredAt":"2026-06-03 11:05:31", "idempotencyKey":null,
                  "afterSaleId":"802", "failureReason":"支付状态不支持此次退款", "refundAttempt":2,
                  "cumulativeRefundAmount":null, "manualRefundKey":null
                }
                """);

        assertThat(sent).usingRecursiveComparison().isEqualTo(new OrderRefundedMessage(
                null, "ORD-2", 102L, null, "FULL", "FAILED",
                LocalDateTime.of(2026, 6, 3, 11, 5, 31), null,
                802L, "支付状态不支持此次退款", 2, null, null));
        assertThat(sent.cumulativeAmount()).isNull();
    }

    @Test
    void fallsBackToCurrentAmountWithoutPopulatingMissingLegacyFields() {
        OrderRefundedMessage sent = publish(Delivery.SEND_OK, null, """
                {
                  "refundNo":"REF-3", "orderNo":"ORD-3", "userId":"103",
                  "refundAmount":18.75, "refundType":"PARTIAL", "refundStatus":"SUCCESS",
                  "occurredAt":"2026-06-02 09:30:15", "idempotencyKey":"payment-refund:ORD-3:REF-3",
                  "afterSaleId":"803", "failureReason":null, "refundAttempt":1
                }
                """);

        assertThat(sent).usingRecursiveComparison().isEqualTo(new OrderRefundedMessage(
                "REF-3", "ORD-3", 103L, new BigDecimal("18.75"), "PARTIAL", "SUCCESS",
                LocalDateTime.of(2026, 6, 2, 9, 30, 15), "payment-refund:ORD-3:REF-3",
                803L, null, 1, null, null));
        assertThat(sent.cumulativeAmount()).isEqualTo(new BigDecimal("18.75"));
    }

    enum Delivery {
        SEND_OK, FLUSH_DISK_TIMEOUT, FLUSH_SLAVE_TIMEOUT, SLAVE_NOT_AVAILABLE,
        NULL_RESULT, NULL_STATUS, EXCEPTION
    }

    @ParameterizedTest
    @EnumSource(Delivery.class)
    void publishesAfterSaleSuccess(Delivery delivery) {
        OrderRefundedMessage actual = publish(delivery, "253:1", """
                {
                  "refundNo":"REF-12", "orderNo":"ORD-41", "userId":81,
                  "refundAmount":70.00, "refundType":"FULL", "refundStatus":"SUCCESS",
                  "occurredAt":"2026-06-02 13:41:25", "idempotencyKey":"payment-refund:ORD-41:REF-12",
                  "afterSaleId":253, "failureReason":null, "refundAttempt":1,
                  "cumulativeRefundAmount":100.00, "manualRefundKey":null
                }
                """);

        assertThat(actual).usingRecursiveComparison().isEqualTo(new OrderRefundedMessage(
                "REF-12", "ORD-41", 81L, new BigDecimal("70.00"), "FULL", "SUCCESS",
                LocalDateTime.of(2026, 6, 2, 13, 41, 25), "payment-refund:ORD-41:REF-12",
                253L, null, 1, new BigDecimal("100.00"), null));
    }

    @ParameterizedTest
    @EnumSource(Delivery.class)
    void publishesManualRefundFailure(Delivery delivery) {
        OrderRefundedMessage actual = publish(delivery, "ORD-52:REQ-91", """
                {
                  "refundNo":null, "orderNo":"ORD-52", "userId":92,
                  "refundAmount":null, "refundType":"FULL", "refundStatus":"FAILED",
                  "occurredAt":"2026-06-03 14:52:36", "idempotencyKey":null,
                  "afterSaleId":null, "failureReason":"支付状态不支持此次退款", "refundAttempt":0,
                  "cumulativeRefundAmount":null, "manualRefundKey":"ORD-52:REQ-91"
                }
                """);

        assertThat(actual).usingRecursiveComparison().isEqualTo(new OrderRefundedMessage(
                null, "ORD-52", 92L, null, "FULL", "FAILED",
                LocalDateTime.of(2026, 6, 3, 14, 52, 36), null, null,
                "支付状态不支持此次退款", 0, null, "ORD-52:REQ-91"));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void continuesBatchAfterMalformedRefund(boolean failureRecorded) {
        OutboxMessage broken = new OutboxMessage();
        broken.setId(LEASE.messageId());
        broken.setTopic(TOPIC);
        broken.setAggregateId("801:1");
        broken.setPayloadJson("{");

        var nextLease = new OutboxLease(43L, LocalDateTime.of(2026, 6, 3, 12, 6), 1);
        OutboxMessage next = new OutboxMessage();
        next.setId(nextLease.messageId());
        next.setTopic(TOPIC);
        next.setAggregateId("802:2");
        next.setPayloadJson("""
                {
                  "refundNo":"REF-2", "orderNo":"ORD-2", "userId":102,
                  "refundAmount":12.30, "refundType":"FULL", "refundStatus":"SUCCESS",
                  "occurredAt":"2026-06-03 11:05:31", "idempotencyKey":"payment-refund:ORD-2:REF-2",
                  "afterSaleId":802, "refundAttempt":2, "cumulativeRefundAmount":12.30
                }
                """);
        when(outboxService.loadPendingBatch(20)).thenReturn(List.of(broken, next));
        when(outboxService.markSending(broken)).thenReturn(Optional.of(LEASE));
        when(outboxService.markSending(next)).thenReturn(Optional.of(nextLease));
        when(outboxService.markFailed(same(LEASE), anyString())).thenReturn(failureRecorded);
        var result = new SendResult();
        result.setSendStatus(SendStatus.SEND_OK);
        when(rocketMQTemplate.syncSend(eq(TOPIC), any(OrderRefundedMessage.class))).thenReturn(result);
        when(outboxService.markSent(nextLease)).thenReturn(true);

        new PaymentOutboxPublisher(outboxService, rocketMQTemplate, JsonMapper.builder().build()).publishPendingMessages();

        verify(outboxService).loadPendingBatch(20);
        verify(outboxService).markSending(same(broken));
        verify(outboxService).markFailed(same(LEASE), anyString());
        verify(outboxService).markSending(same(next));
        var payload = ArgumentCaptor.forClass(OrderRefundedMessage.class);
        verify(rocketMQTemplate).syncSend(eq(TOPIC), payload.capture());
        assertThat(payload.getValue()).usingRecursiveComparison().isEqualTo(new OrderRefundedMessage(
                "REF-2", "ORD-2", 102L, new BigDecimal("12.30"), "FULL", "SUCCESS",
                LocalDateTime.of(2026, 6, 3, 11, 5, 31), "payment-refund:ORD-2:REF-2",
                802L, null, 2, new BigDecimal("12.30"), null));
        verify(outboxService).markSent(same(nextLease));
        verifyNoMoreInteractions(rocketMQTemplate, outboxService);
    }

    private OrderRefundedMessage publish(Delivery delivery, String outcomeKey, String json) {
        OutboxMessage row = new OutboxMessage();
        row.setId(LEASE.messageId());
        row.setTopic(TOPIC);
        row.setAggregateId(outcomeKey);
        row.setPayloadJson(json);
        when(outboxService.loadPendingBatch(20)).thenReturn(List.of(row));
        when(outboxService.markSending(row)).thenReturn(Optional.of(LEASE));

        var send = when(rocketMQTemplate.syncSend(eq(TOPIC), any(OrderRefundedMessage.class)));
        switch (delivery) {
            case EXCEPTION -> send.thenThrow(new IllegalStateException("mq down"));
            case NULL_RESULT -> send.thenReturn(null);
            default -> {
                SendResult result = new SendResult();
                result.setSendStatus(delivery == Delivery.NULL_STATUS ? null : SendStatus.valueOf(delivery.name()));
                send.thenReturn(result);
            }
        }
        String failure = switch (delivery) {
            case SEND_OK -> null;
            case EXCEPTION -> "mq down";
            case NULL_RESULT, NULL_STATUS -> "RocketMQ send unconfirmed: null";
            default -> "RocketMQ send unconfirmed: " + delivery;
        };
        if (failure == null) {
            when(outboxService.markSent(LEASE)).thenReturn(true);
        } else {
            when(outboxService.markFailed(LEASE, failure)).thenReturn(true);
        }

        new PaymentOutboxPublisher(outboxService, rocketMQTemplate, JsonMapper.builder().build()).publishPendingMessages();

        var payload = ArgumentCaptor.forClass(OrderRefundedMessage.class);
        verify(rocketMQTemplate).syncSend(eq(TOPIC), payload.capture());
        verify(outboxService).loadPendingBatch(20);
        verify(outboxService).markSending(same(row));
        if (failure == null) {
            verify(outboxService).markSent(same(LEASE));
        } else {
            verify(outboxService).markFailed(same(LEASE), eq(failure));
        }
        verifyNoMoreInteractions(rocketMQTemplate, outboxService);
        return payload.getValue();
    }
}

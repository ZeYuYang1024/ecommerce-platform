package com.ecommerce.payment.outbox;

import com.ecommerce.common.dto.OrderRefundedMessage;
import com.ecommerce.common.outbox.OutboxLease;
import com.ecommerce.common.outbox.OutboxMessage;
import com.ecommerce.common.outbox.OutboxService;
import org.apache.rocketmq.client.producer.SendResult;
import org.apache.rocketmq.client.producer.SendStatus;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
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

    private OrderRefundedMessage publish(Delivery delivery, String outcomeKey, String json) {
        OutboxService outbox = mock(OutboxService.class);
        RocketMQTemplate broker = mock(RocketMQTemplate.class);
        OutboxLease lease = new OutboxLease(37L, LocalDateTime.of(2026, 6, 3, 15, 0), 2);
        OutboxMessage row = new OutboxMessage();
        row.setId(lease.messageId());
        row.setTopic(TOPIC);
        row.setAggregateId(outcomeKey);
        row.setPayloadJson(json);
        when(outbox.loadPendingBatch(20)).thenReturn(List.of(row));
        when(outbox.markSending(row)).thenReturn(Optional.of(lease));

        var send = when(broker.syncSend(eq(TOPIC), any(OrderRefundedMessage.class)));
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
            when(outbox.markSent(lease)).thenReturn(true);
        } else {
            when(outbox.markFailed(lease, failure)).thenReturn(true);
        }

        new PaymentOutboxPublisher(outbox, broker, JsonMapper.builder().build()).publishPendingMessages();

        var payload = ArgumentCaptor.forClass(OrderRefundedMessage.class);
        verify(broker).syncSend(eq(TOPIC), payload.capture());
        verify(outbox).loadPendingBatch(20);
        verify(outbox).markSending(same(row));
        if (failure == null) {
            verify(outbox).markSent(same(lease));
        } else {
            verify(outbox).markFailed(same(lease), eq(failure));
        }
        verifyNoMoreInteractions(broker, outbox);
        return payload.getValue();
    }
}

package com.ecommerce.payment.outbox;

import com.ecommerce.common.dto.OrderRefundedMessage;
import com.ecommerce.common.outbox.OutboxLease;
import com.ecommerce.common.outbox.OutboxMessage;
import com.ecommerce.common.outbox.OutboxService;
import org.apache.rocketmq.client.producer.SendResult;
import org.apache.rocketmq.client.producer.SendStatus;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.junit.jupiter.api.Test;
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

class PaymentRefundOutboxContractTest {
    private static final String TOPIC = "order-refunded";

    @Test
    void manualSuccessPreservesBothKeysAndDistinctAmounts() {
        var sent = publish("""
                {
                  "refundNo":"REF101", "orderNo":"ORD1", "userId":"9007199254740993",
                  "refundAmount":30.25, "refundType":"FULL", "refundStatus":"SUCCESS",
                  "occurredAt":"2026-05-28 10:01:02", "idempotencyKey":"payment-refund:ORD1:REF101",
                  "afterSaleId":null, "failureReason":null, "refundAttempt":2,
                  "cumulativeRefundAmount":100.00, "manualRefundKey":"ORD1:manual-17"
                }
                """);

        assertThat(sent.getRefundNo()).isEqualTo("REF101");
        assertThat(sent.getOrderNo()).isEqualTo("ORD1");
        assertThat(sent.getUserId()).isEqualTo(9007199254740993L);
        assertThat(sent.getRefundAmount()).isEqualByComparingTo("30.25");
        assertThat(sent.getRefundType()).isEqualTo("FULL");
        assertThat(sent.getRefundStatus()).isEqualTo("SUCCESS");
        assertThat(sent.getOccurredAt()).isEqualTo(LocalDateTime.of(2026, 5, 28, 10, 1, 2));
        assertThat(sent.getIdempotencyKey()).isEqualTo("payment-refund:ORD1:REF101");
        assertThat(sent.getAfterSaleId()).isNull();
        assertThat(sent.getFailureReason()).isNull();
        assertThat(sent.getRefundAttempt()).isEqualTo(2);
        assertThat(sent.getCumulativeRefundAmount()).isEqualByComparingTo("100.00");
        assertThat(sent.getManualRefundKey()).as("manualRefundKey").isEqualTo("ORD1:manual-17");
        assertThat(sent.cumulativeAmount()).isEqualByComparingTo("100.00");
    }

    @Test
    void afterSaleFailurePreservesAttemptAndReason() {
        var sent = publish("""
                {
                  "refundNo":null, "orderNo":"ORD2", "userId":"42",
                  "refundAmount":null, "refundType":"FULL", "refundStatus":"FAILED",
                  "occurredAt":"2026-05-28 11:02:03", "idempotencyKey":null,
                  "afterSaleId":"9007199254740995", "failureReason":"Payment not found",
                  "refundAttempt":3, "cumulativeRefundAmount":null, "manualRefundKey":null
                }
                """);

        assertThat(sent.getRefundNo()).isNull();
        assertThat(sent.getOrderNo()).isEqualTo("ORD2");
        assertThat(sent.getUserId()).isEqualTo(42L);
        assertThat(sent.getRefundAmount()).isNull();
        assertThat(sent.getRefundType()).isEqualTo("FULL");
        assertThat(sent.getRefundStatus()).isEqualTo("FAILED");
        assertThat(sent.getOccurredAt()).isEqualTo(LocalDateTime.of(2026, 5, 28, 11, 2, 3));
        assertThat(sent.getIdempotencyKey()).isNull();
        assertThat(sent.getAfterSaleId()).isEqualTo(9007199254740995L);
        assertThat(sent.getFailureReason()).isEqualTo("Payment not found");
        assertThat(sent.getRefundAttempt()).isEqualTo(3);
        assertThat(sent.getCumulativeRefundAmount()).isNull();
        assertThat(sent.getManualRefundKey()).isNull();
        assertThat(sent.cumulativeAmount()).isNull();
    }

    @Test
    void legacySuccessFallsBackToSingleRefundAmount() {
        var sent = publish("""
                {
                  "refundNo":"REF303", "orderNo":"ORD3", "userId":"43",
                  "refundAmount":15.50, "refundType":"PARTIAL", "refundStatus":"SUCCESS",
                  "occurredAt":"2026-05-28 12:03:04", "idempotencyKey":"payment-refund:ORD3:REF303",
                  "afterSaleId":"731", "failureReason":null, "refundAttempt":1
                }
                """);

        assertThat(sent.getRefundNo()).isEqualTo("REF303");
        assertThat(sent.getOrderNo()).isEqualTo("ORD3");
        assertThat(sent.getUserId()).isEqualTo(43L);
        assertThat(sent.getRefundAmount()).isEqualByComparingTo("15.50");
        assertThat(sent.getRefundType()).isEqualTo("PARTIAL");
        assertThat(sent.getRefundStatus()).isEqualTo("SUCCESS");
        assertThat(sent.getOccurredAt()).isEqualTo(LocalDateTime.of(2026, 5, 28, 12, 3, 4));
        assertThat(sent.getIdempotencyKey()).isEqualTo("payment-refund:ORD3:REF303");
        assertThat(sent.getAfterSaleId()).isEqualTo(731L);
        assertThat(sent.getFailureReason()).isNull();
        assertThat(sent.getRefundAttempt()).isEqualTo(1);
        assertThat(sent.getCumulativeRefundAmount()).isNull();
        assertThat(sent.getManualRefundKey()).isNull();
        assertThat(sent.cumulativeAmount()).isEqualByComparingTo("15.50");
    }

    private OrderRefundedMessage publish(String json) {
        var outbox = mock(OutboxService.class);
        var mq = mock(RocketMQTemplate.class);
        var message = new OutboxMessage();
        message.setId(10L);
        message.setTopic(TOPIC);
        message.setPayloadJson(json);
        var lease = new OutboxLease(message.getId(), LocalDateTime.of(2026, 5, 28, 13, 0), 1);
        when(outbox.loadPendingBatch(1)).thenReturn(List.of(message));
        when(outbox.markSending(message)).thenReturn(Optional.of(lease));
        when(outbox.markSent(same(lease))).thenReturn(true);
        var result = new SendResult();
        result.setSendStatus(SendStatus.SEND_OK);
        when(mq.syncSend(eq(TOPIC), any(OrderRefundedMessage.class))).thenReturn(result);

        new PaymentOutboxPublisher(outbox, mq, JsonMapper.builder().build(), 1).publishPendingMessages();

        var payload = ArgumentCaptor.forClass(OrderRefundedMessage.class);
        verify(outbox).loadPendingBatch(1);
        verify(outbox).markSending(message);
        verify(mq).syncSend(eq(TOPIC), payload.capture());
        verify(outbox).markSent(same(lease));
        verifyNoMoreInteractions(outbox, mq);
        return payload.getValue();
    }
}

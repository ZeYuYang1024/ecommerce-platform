package com.ecommerce.payment.outbox;

import com.ecommerce.common.dto.OrderPaidMessage;
import com.ecommerce.common.dto.OrderRefundedMessage;
import com.ecommerce.common.outbox.OutboxLease;
import com.ecommerce.common.outbox.OutboxMessage;
import com.ecommerce.common.outbox.OutboxService;
import com.ecommerce.common.outbox.OutboxPersistenceException;
import org.apache.rocketmq.client.producer.SendResult;
import org.apache.rocketmq.client.producer.SendStatus;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.json.JsonMapper;

import java.time.LocalDateTime;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PaymentOutboxPublisherTest {
    private static final String TOPIC = "order-paid";
    private static final OutboxLease LEASE = new OutboxLease(10L, LocalDateTime.of(2026, 5, 28, 10, 2), 0);

    @Mock
    private OutboxService outboxService;

    @Mock
    private RocketMQTemplate rocketMQTemplate;

    @Mock
    private JsonMapper jsonMapper;

    @Test
    void publishPendingMessagesShouldSendAndMarkSent() throws Exception {
        OutboxMessage message = new OutboxMessage();
        message.setId(1L);
        message.setTopic("order-paid");
        message.setAggregateId("ORD-1");
        message.setPayloadJson("{\"orderNo\":\"ORD-1\"}");
        OrderPaidMessage payload = new OrderPaidMessage("ORD-1", 1, LocalDateTime.of(2026, 5, 28, 10, 0));
        when(outboxService.loadPendingBatch(20)).thenReturn(List.of(message));
        OutboxLease lease = new OutboxLease(message.getId(), LEASE.leaseUntil(), 0);
        when(outboxService.markSending(message)).thenReturn(Optional.of(lease));
        when(jsonMapper.readValue(message.getPayloadJson(), OrderPaidMessage.class)).thenReturn(payload);

        PaymentOutboxPublisher publisher = new PaymentOutboxPublisher(outboxService, rocketMQTemplate, jsonMapper);
        when(rocketMQTemplate.syncSend("order-paid", payload)).thenReturn(sendResult(SendStatus.SEND_OK));

        publisher.publishPendingMessages();

        verify(rocketMQTemplate).syncSend("order-paid", payload);
        verify(outboxService).markSent(lease);
    }

    @Test
    void publishPendingMessagesShouldMarkFailedWhenSendFails() throws Exception {
        OutboxMessage message = new OutboxMessage();
        message.setId(2L);
        message.setTopic("order-paid");
        message.setAggregateId("ORD-2");
        message.setPayloadJson("{\"orderNo\":\"ORD-2\"}");
        OrderPaidMessage payload = new OrderPaidMessage("ORD-2", 5, LocalDateTime.of(2026, 5, 28, 11, 0));
        when(outboxService.loadPendingBatch(20)).thenReturn(List.of(message));
        OutboxLease lease = new OutboxLease(message.getId(), LEASE.leaseUntil(), 0);
        when(outboxService.markSending(message)).thenReturn(Optional.of(lease));
        when(jsonMapper.readValue(message.getPayloadJson(), OrderPaidMessage.class)).thenReturn(payload);
        doThrow(new RuntimeException("mq down")).when(rocketMQTemplate).syncSend(eq("order-paid"), any(OrderPaidMessage.class));

        PaymentOutboxPublisher publisher = new PaymentOutboxPublisher(outboxService, rocketMQTemplate, jsonMapper);
        publisher.publishPendingMessages();

        verify(outboxService).markFailed(lease, "mq down");
        verify(outboxService, never()).markSent(lease);
    }

    @Test
    void publishPendingMessagesShouldSendRefundMessageAndMarkSent() throws Exception {
        OutboxMessage message = new OutboxMessage();
        message.setId(3L);
        message.setTopic("order-refunded");
        message.setAggregateId("ORD-3");
        message.setPayloadJson("{\"orderNo\":\"ORD-3\",\"refundNo\":\"REF-3\"}");
        OrderRefundedMessage payload = new OrderRefundedMessage(
                "REF-3", "ORD-3", 1L, new BigDecimal("88.00"), "FULL", "SUCCESS",
                LocalDateTime.of(2026, 6, 2, 13, 0), "payment-refund:ORD-3:REF-3");
        when(outboxService.loadPendingBatch(20)).thenReturn(List.of(message));
        OutboxLease lease = new OutboxLease(message.getId(), LEASE.leaseUntil(), 0);
        when(outboxService.markSending(message)).thenReturn(Optional.of(lease));
        when(jsonMapper.readValue(message.getPayloadJson(), OrderRefundedMessage.class)).thenReturn(payload);

        PaymentOutboxPublisher publisher = new PaymentOutboxPublisher(outboxService, rocketMQTemplate, jsonMapper);
        when(rocketMQTemplate.syncSend("order-refunded", payload)).thenReturn(sendResult(SendStatus.SEND_OK));

        publisher.publishPendingMessages();

        verify(rocketMQTemplate).syncSend("order-refunded", payload);
        verify(outboxService).markSent(lease);
    }

    @Test
    void shouldSkipSendWhenAnotherInstanceClaimsTheRow() {
        OutboxMessage message = candidate();
        when(outboxService.markSending(message)).thenReturn(Optional.empty());

        runPublisher();

        verifyNoInteractions(rocketMQTemplate);
        verify(outboxService, never()).markSent(any());
        verify(outboxService, never()).markFailed(any(), any());
    }

    @ParameterizedTest
    @MethodSource("unconfirmedResults")
    void shouldRetryWhenRocketMqDoesNotConfirm(SendResult result, String status) {
        OutboxMessage message = candidate();
        when(outboxService.markSending(message)).thenReturn(Optional.of(LEASE));
        when(rocketMQTemplate.syncSend(eq(TOPIC), any(OrderPaidMessage.class))).thenReturn(result);

        runPublisher();

        verify(outboxService).markFailed(LEASE, "RocketMQ send unconfirmed: " + status);
        verify(outboxService, never()).markSent(any());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void shouldNotMarkAnAcknowledgedSendFailedWhenTheCompletionDoesNotSucceed(boolean databaseError) {
        OutboxMessage message = candidate();
        when(outboxService.markSending(message)).thenReturn(Optional.of(LEASE));
        when(rocketMQTemplate.syncSend(eq(TOPIC), any(OrderPaidMessage.class))).thenReturn(sendResult(SendStatus.SEND_OK));
        if (databaseError) {
            var failure = new OutboxPersistenceException("markSent", new IllegalStateException("DB unavailable"));
            when(outboxService.markSent(LEASE)).thenThrow(failure);
            assertThatThrownBy(this::runPublisher).isSameAs(failure);
        } else {
            when(outboxService.markSent(LEASE)).thenReturn(false);
            runPublisher();
        }

        verify(outboxService).markSent(LEASE);
        verify(outboxService, never()).markFailed(any(), any());
    }

    private OutboxMessage candidate() {
        OutboxMessage message = new OutboxMessage();
        message.setId(LEASE.messageId());
        message.setTopic(TOPIC);
        message.setPayloadJson("{\"orderNo\":\"ORD-TEST\"}");
        when(outboxService.loadPendingBatch(20)).thenReturn(List.of(message));
        return message;
    }

    private void runPublisher() {
        new PaymentOutboxPublisher(outboxService, rocketMQTemplate, JsonMapper.builder().build(), 20)
                .publishPendingMessages();
    }

    private static Stream<Arguments> unconfirmedResults() {
        return Stream.of(
                Arguments.of(null, "null"),
                Arguments.of(sendResult(null), "null"),
                Arguments.of(sendResult(SendStatus.FLUSH_DISK_TIMEOUT), "FLUSH_DISK_TIMEOUT"),
                Arguments.of(sendResult(SendStatus.FLUSH_SLAVE_TIMEOUT), "FLUSH_SLAVE_TIMEOUT"),
                Arguments.of(sendResult(SendStatus.SLAVE_NOT_AVAILABLE), "SLAVE_NOT_AVAILABLE"));
    }

    private static SendResult sendResult(SendStatus status) {
        SendResult result = new SendResult();
        result.setSendStatus(status);
        return result;
    }
}

package com.ecommerce.logistics.outbox;

import com.ecommerce.common.dto.OrderDeliveredMessage;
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
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class LogisticsOutboxPublisherTest {
    private static final String TOPIC = "order-delivered";
    private static final OutboxLease LEASE = new OutboxLease(10L, LocalDateTime.of(2026, 5, 28, 10, 2), 0);

    @Mock
    private OutboxService outboxService;

    @Mock
    private RocketMQTemplate rocketMQTemplate;

    @Test
    void shouldCompleteTheLeaseForAnAcknowledgedSendWithTheExistingPayloadType() {
        OutboxMessage message = candidate();
        when(outboxService.markSending(message)).thenReturn(Optional.of(LEASE));
        when(rocketMQTemplate.syncSend(eq(TOPIC), any(OrderDeliveredMessage.class))).thenReturn(sendResult(SendStatus.SEND_OK));
        when(outboxService.markSent(LEASE)).thenReturn(true);

        runPublisher();

        verify(outboxService).markSent(LEASE);
        verify(outboxService, never()).markFailed(any(), any());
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
        when(rocketMQTemplate.syncSend(eq(TOPIC), any(OrderDeliveredMessage.class))).thenReturn(result);

        runPublisher();

        verify(outboxService).markFailed(LEASE, "RocketMQ send unconfirmed: " + status);
        verify(outboxService, never()).markSent(any());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void shouldNotMarkAnAcknowledgedSendFailedWhenTheCompletionDoesNotSucceed(boolean databaseError) {
        OutboxMessage message = candidate();
        when(outboxService.markSending(message)).thenReturn(Optional.of(LEASE));
        when(rocketMQTemplate.syncSend(eq(TOPIC), any(OrderDeliveredMessage.class))).thenReturn(sendResult(SendStatus.SEND_OK));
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
        message.setPayloadJson("{\"orderNo\":\"ORD-TEST\",\"wholeOrder\":true}");
        when(outboxService.loadPendingBatch(50)).thenReturn(List.of(message));
        return message;
    }

    private void runPublisher() {
        new LogisticsOutboxPublisher(outboxService, rocketMQTemplate, JsonMapper.builder().build(), 50)
                .publishPending();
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

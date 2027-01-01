package com.ecommerce.product.outbox;

import com.ecommerce.common.dto.ProductCreatedMessage;
import com.ecommerce.common.dto.ProductSearchSyncMessage;
import com.ecommerce.common.dto.ReviewCreatedMessage;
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
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.json.JsonMapper;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ProductOutboxPublisherTest {
    private static final String TOPIC = "product-created";
    private static final OutboxLease LEASE = new OutboxLease(10L, LocalDateTime.of(2026, 5, 28, 10, 2), 0);

    @Mock
    private OutboxService outboxService;

    @Mock
    private RocketMQTemplate rocketMQTemplate;

    @Test
    void shouldPublishAllValidPayloadsAndFailOnlyInvalidLeasesInMixedBatch() {
        var product = new OutboxLease(11L, LEASE.leaseUntil(), 0);
        var malformed = new OutboxLease(12L, LEASE.leaseUntil(), 1);
        var unknown = new OutboxLease(13L, LEASE.leaseUntil(), 2);
        var review = new OutboxLease(14L, LEASE.leaseUntil(), 3);
        var search = new OutboxLease(15L, LEASE.leaseUntil(), 4);
        var batch = List.of(
                claimable(product, TOPIC, "{\"spuId\":5000000001,\"skuId\":5000000002}"),
                claimable(malformed, TOPIC, "{\"spuId\":"),
                claimable(unknown, "unknown-topic", "{}"),
                claimable(review, "review-created", """
                        {"reviewId":5000000003,"userId":5000000004,"orderId":5000000005,"hasImages":true}
                        """),
                claimable(search, "product-search-sync", "{\"spuId\":5000000006,\"action\":\"DELETE\"}"));
        when(outboxService.loadPendingBatch(20)).thenReturn(batch);
        when(rocketMQTemplate.syncSend(any(), (Object) any())).thenReturn(sendResult(SendStatus.SEND_OK));
        when(outboxService.markSent(any())).thenReturn(true);
        when(outboxService.markFailed(any(), any())).thenReturn(true);

        runPublisher();

        var topics = ArgumentCaptor.forClass(String.class);
        var payloads = ArgumentCaptor.forClass(Object.class);
        verify(rocketMQTemplate, times(3)).syncSend(topics.capture(), payloads.capture());
        assertThat(topics.getAllValues()).containsExactly(TOPIC, "review-created", "product-search-sync");
        assertThat(payloads.getAllValues()).containsExactly(
                new ProductCreatedMessage(5_000_000_001L, 5_000_000_002L),
                new ReviewCreatedMessage(5_000_000_003L, 5_000_000_004L, 5_000_000_005L, true),
                new ProductSearchSyncMessage(5_000_000_006L, ProductSearchSyncMessage.Action.DELETE));

        var sent = ArgumentCaptor.forClass(OutboxLease.class);
        var failed = ArgumentCaptor.forClass(OutboxLease.class);
        var reasons = ArgumentCaptor.forClass(String.class);
        verify(outboxService, times(3)).markSent(sent.capture());
        verify(outboxService, times(2)).markFailed(failed.capture(), reasons.capture());
        assertThat(sent.getAllValues()).containsExactlyInAnyOrder(product, review, search);
        assertThat(failed.getAllValues()).containsExactlyInAnyOrder(malformed, unknown);
        assertThat(reasons.getAllValues()).allSatisfy(reason -> assertThat(reason).isNotBlank());
        verify(outboxService).loadPendingBatch(20);
        batch.forEach(message -> verify(outboxService).markSending(message));
        verifyNoMoreInteractions(outboxService, rocketMQTemplate);
    }

    private OutboxMessage claimable(OutboxLease lease, String topic, String json) {
        OutboxMessage message = new OutboxMessage();
        message.setId(lease.messageId());
        message.setTopic(topic);
        message.setPayloadJson(json);
        when(outboxService.markSending(message)).thenReturn(Optional.of(lease));
        return message;
    }

    @Test
    void shouldCompleteTheLeaseForAnAcknowledgedSendWithTheExistingPayloadType() {
        OutboxMessage message = candidate();
        when(outboxService.markSending(message)).thenReturn(Optional.of(LEASE));
        when(rocketMQTemplate.syncSend(eq(TOPIC), any(ProductCreatedMessage.class))).thenReturn(sendResult(SendStatus.SEND_OK));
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
        when(rocketMQTemplate.syncSend(eq(TOPIC), any(ProductCreatedMessage.class))).thenReturn(result);

        runPublisher();

        verify(outboxService).markFailed(LEASE, "RocketMQ send unconfirmed: " + status);
        verify(outboxService, never()).markSent(any());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void shouldNotMarkAnAcknowledgedSendFailedWhenTheCompletionDoesNotSucceed(boolean databaseError) {
        OutboxMessage message = candidate();
        when(outboxService.markSending(message)).thenReturn(Optional.of(LEASE));
        when(rocketMQTemplate.syncSend(eq(TOPIC), any(ProductCreatedMessage.class))).thenReturn(sendResult(SendStatus.SEND_OK));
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
        message.setPayloadJson("{\"spuId\":7}");
        when(outboxService.loadPendingBatch(20)).thenReturn(List.of(message));
        return message;
    }

    private void runPublisher() {
        new ProductOutboxPublisher(outboxService, rocketMQTemplate, JsonMapper.builder().build(), 20)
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

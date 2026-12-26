package com.ecommerce.outbox.rocketmq;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.ecommerce.common.outbox.DefaultOutboxRelay;
import com.ecommerce.common.outbox.OutboxLease;
import com.ecommerce.common.outbox.OutboxMessage;
import com.ecommerce.common.outbox.OutboxPayloadReader;
import com.ecommerce.common.outbox.OutboxPersistenceException;
import com.ecommerce.common.outbox.OutboxRelay;
import com.ecommerce.common.outbox.OutboxService;
import com.ecommerce.common.outbox.RelayRunResult;
import com.ecommerce.common.outbox.TopicDescriptor;
import com.ecommerce.common.outbox.TopicRegistry;

import org.apache.rocketmq.client.exception.MQClientException;
import org.apache.rocketmq.client.producer.SendStatus;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.messaging.MessagingException;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

class RocketMQOutboxRelayIntegrationTest {

    private static final String TOPIC = "test-event";
    private static final int BATCH_SIZE = 5;
    private static final LocalDateTime LEASE_UNTIL = LocalDateTime.of(2026, 5, 28, 10, 2);

    private final OutboxService service = mock(OutboxService.class);
    private final OutboxPayloadReader reader = mock(OutboxPayloadReader.class);
    private final RocketMQTemplate template = mock(RocketMQTemplate.class);
    private final OutboxRelay relay =
            new DefaultOutboxRelay(
                    service,
                    TopicRegistry.of(List.of(TopicDescriptor.of(TOPIC, Payload.class))),
                    reader,
                    new RocketMQOutboxTransport(template),
                    BATCH_SIZE);
    private final Candidate first = candidate(1);
    private final Candidate next = candidate(2);

    @Test
    void confirmsTheClaimOnlyAfterTemplateSendOk() {
        batch(first);
        confirms(first);
        when(service.markSent(same(first.lease()))).thenReturn(true);

        assertThat(relay.runOnce()).isEqualTo(new RelayRunResult(1, 1, 1, 0, 0, 0, 0, 0));

        var order = inOrder(service, reader, template);
        order.verify(service).loadPendingBatch(BATCH_SIZE);
        order.verify(service).markSending(same(first.message()));
        order.verify(reader).read(first.message().getPayloadJson(), Payload.class);
        order.verify(template).syncSend(eq(TOPIC), same(first.payload()));
        order.verify(service).markSent(same(first.lease()));
        verifyNoMoreInteractions(service, reader, template);
    }

    @ParameterizedTest
    @CsvSource({
        "NON_OK, RocketMQ send unconfirmed for topic test-event: FLUSH_DISK_TIMEOUT",
        "EMPTY, RocketMQ send unconfirmed for topic test-event: null",
        "EXCEPTION, RocketMQ send failed for topic test-event"
    })
    void unconfirmedOrCheckedFailureRetriesOnlyThatLeaseAndContinues(
            TransportOutcome outcome, String detail) {
        batch(first, next);
        var send = when(template.syncSend(eq(TOPIC), same(first.payload())));
        switch (outcome) {
            case NON_OK ->
                    send.thenReturn(
                            RocketMQOutboxTransportTest.result(SendStatus.FLUSH_DISK_TIMEOUT));
            case EMPTY -> send.thenReturn(null);
            case EXCEPTION ->
                    send.thenThrow(
                            new MessagingException(
                                    "sdk", new MQClientException("service unavailable", null)));
        }
        confirms(next);
        String expectedError = "RETRYABLE_SEND_FAILURE: " + detail;
        when(service.markFailed(same(first.lease()), eq(expectedError))).thenReturn(true);
        when(service.markSent(same(next.lease()))).thenReturn(true);

        assertThat(relay.runOnce()).isEqualTo(new RelayRunResult(2, 2, 1, 1, 0, 0, 0, 0));

        var order = inOrder(service, template);
        order.verify(service).loadPendingBatch(BATCH_SIZE);
        order.verify(service).markSending(same(first.message()));
        order.verify(template).syncSend(eq(TOPIC), same(first.payload()));
        order.verify(service).markFailed(same(first.lease()), eq(expectedError));
        order.verify(service).markSending(same(next.message()));
        order.verify(template).syncSend(eq(TOPIC), same(next.payload()));
        order.verify(service).markSent(same(next.lease()));
        verifyNoMoreInteractions(service, template);
    }

    @Test
    void programmingErrorAbortsTheBatchWithoutUpdatingTheLease() {
        batch(first, next);
        var bug = new IllegalStateException("application defect");
        when(template.syncSend(eq(TOPIC), same(first.payload())))
                .thenThrow(new MessagingException("template wrapper", bug));

        assertThatThrownBy(relay::runOnce).isSameAs(bug);

        verifyOnlyFirstClaimWasSent();
    }

    @Test
    void wrappedInterruptionAbortsTheBatchWithoutUpdatingTheLease() {
        batch(first, next);
        var failure =
                new MessagingException(
                        "template",
                        new MQClientException(
                                "sdk", new IllegalStateException(new InterruptedException())));
        when(template.syncSend(eq(TOPIC), same(first.payload()))).thenThrow(failure);

        try {
            assertThatThrownBy(relay::runOnce).isSameAs(failure);
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
            verifyOnlyFirstClaimWasSent();
        } finally {
            Thread.interrupted();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void confirmedSendFollowedByRejectedOrFailedCasDoesNotBecomeSendFailure(boolean databaseError) {
        batch(first, next);
        confirms(first);
        confirms(next);
        var completion = when(service.markSent(same(first.lease())));
        if (databaseError) {
            completion.thenThrow(
                    new OutboxPersistenceException("markSent", new IllegalStateException("db")));
        } else {
            completion.thenReturn(false);
        }
        when(service.markSent(same(next.lease()))).thenReturn(true);

        assertThat(relay.runOnce())
                .isEqualTo(
                        databaseError
                                ? new RelayRunResult(2, 2, 1, 0, 0, 0, 0, 1)
                                : new RelayRunResult(2, 2, 1, 0, 0, 0, 1, 0));

        var order = inOrder(service, template);
        order.verify(service).loadPendingBatch(BATCH_SIZE);
        order.verify(service).markSending(same(first.message()));
        order.verify(template).syncSend(eq(TOPIC), same(first.payload()));
        order.verify(service).markSent(same(first.lease()));
        order.verify(service).markSending(same(next.message()));
        order.verify(template).syncSend(eq(TOPIC), same(next.payload()));
        order.verify(service).markSent(same(next.lease()));
        verifyNoMoreInteractions(service, template);
    }

    private void batch(Candidate... candidates) {
        when(service.loadPendingBatch(BATCH_SIZE))
                .thenReturn(java.util.Arrays.stream(candidates).map(Candidate::message).toList());
    }

    private void confirms(Candidate row) {
        when(template.syncSend(eq(TOPIC), same(row.payload())))
                .thenReturn(RocketMQOutboxTransportTest.result(SendStatus.SEND_OK));
    }

    private void verifyOnlyFirstClaimWasSent() {
        verify(service).loadPendingBatch(BATCH_SIZE);
        verify(service).markSending(same(first.message()));
        verify(reader).read(first.message().getPayloadJson(), Payload.class);
        verify(template).syncSend(eq(TOPIC), same(first.payload()));
        verifyNoMoreInteractions(service, reader, template);
    }

    private Candidate candidate(long id) {
        var message = new OutboxMessage();
        message.setId(id);
        message.setTopic(TOPIC);
        message.setPayloadJson("{\"id\":" + id + "}");
        var lease = new OutboxLease(id, LEASE_UNTIL, 0);
        var payload = new Payload(id);
        when(service.markSending(same(message))).thenReturn(Optional.of(lease));
        when(reader.read(message.getPayloadJson(), Payload.class)).thenReturn(payload);
        return new Candidate(message, lease, payload);
    }

    private enum TransportOutcome {
        NON_OK,
        EMPTY,
        EXCEPTION
    }

    private record Candidate(OutboxMessage message, OutboxLease lease, Payload payload) {}

    private record Payload(long id) {}
}

package com.ecommerce.common.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CancellationException;

class DefaultOutboxRelayTest {

    private static final String TOPIC = "registered-event";
    private static final String JSON = "{\"amount\":10}";
    private static final LocalDateTime DUE = LocalDateTime.of(2026, 5, 29, 10, 0);
    private static final int BATCH_SIZE = 12;

    private final OutboxService service = mock(OutboxService.class);
    private final OutboxPayloadReader reader = mock(OutboxPayloadReader.class);
    private final OutboxTransport transport = mock(OutboxTransport.class);
    private final OutboxRelay relay =
            new DefaultOutboxRelay(
                    service,
                    TopicRegistry.of(List.of(TopicDescriptor.of(TOPIC, Payload.class))),
                    reader,
                    transport,
                    BATCH_SIZE);
    private final Payload payload = new Payload(10);

    @Test
    void returnsAnEmptyResultWithoutCallingAnyCollaboratorAfterLoad() {
        batch();
        assertThat(relay.runOnce()).isEqualTo(new RelayRunResult(0, 0, 0, 0, 0, 0, 0, 0));
        verify(service).loadPendingBatch(BATCH_SIZE);
        verifyNoMoreInteractions(service);
        verifyNoInteractions(reader, transport);
    }

    @Test
    void claimsThenReadsThenSendsThenCompletesTheIdenticalLeaseWithoutMutatingCandidate() {
        var message = message(1, TOPIC);
        var lease = claim(message);
        batch(message);
        when(reader.read(JSON, Payload.class)).thenReturn(payload);
        when(service.markSent(same(lease))).thenReturn(true);

        assertThat(relay.runOnce()).isEqualTo(new RelayRunResult(1, 1, 1, 0, 0, 0, 0, 0));

        var order = inOrder(service, reader, transport);
        order.verify(service).loadPendingBatch(BATCH_SIZE);
        order.verify(service).markSending(same(message));
        order.verify(reader).read(JSON, Payload.class);
        order.verify(transport).send(eq(TOPIC), same(payload));
        order.verify(service).markSent(same(lease));
        verifyNoMoreInteractions(service, reader, transport);
        assertThat(message).isEqualTo(message(1, TOPIC));
    }

    @Test
    void completesEachSuccessfulMessageBeforeSendingTheNextCandidate() {
        var first = message(1, TOPIC);
        var second = message(2, TOPIC);
        var firstLease = claim(first);
        var secondLease = claim(second);
        batch(first, second);
        when(reader.read(JSON, Payload.class)).thenReturn(payload);
        when(service.markSent(firstLease)).thenReturn(true);
        when(service.markSent(secondLease)).thenReturn(true);

        assertThat(relay.runOnce()).isEqualTo(new RelayRunResult(2, 2, 2, 0, 0, 0, 0, 0));

        var order = inOrder(service, transport);
        order.verify(service).markSending(first);
        order.verify(transport).send(TOPIC, payload);
        order.verify(service).markSent(same(firstLease));
        order.verify(service).markSending(second);
        order.verify(transport).send(TOPIC, payload);
        order.verify(service).markSent(same(secondLease));
    }

    @Test
    void failedClaimSkipsMessageWithoutReadingOrSending() {
        var message = message(1, TOPIC);
        batch(message);
        when(service.markSending(message)).thenReturn(Optional.empty());

        var result = relay.runOnce();
        assertThat(result).isEqualTo(new RelayRunResult(1, 0, 0, 0, 0, 1, 0, 0));
        assertThat(result.hasActivity()).isFalse();
        verify(service).loadPendingBatch(BATCH_SIZE);
        verify(service).markSending(message);
        verifyNoMoreInteractions(service);
        verifyNoInteractions(reader, transport);
    }

    @Test
    void unregisteredTopicIsPermanentlyFailedBeforeReaderOrTransport() {
        var message = message(1, "Unregistered");
        var lease = claim(message);
        batch(message);
        when(service.markPermanentlyFailed(same(lease), eq("UNKNOWN_TOPIC: Unregistered")))
                .thenReturn(true);

        assertThat(relay.runOnce()).isEqualTo(new RelayRunResult(1, 1, 0, 0, 1, 0, 0, 0));
        verify(service).loadPendingBatch(BATCH_SIZE);
        verify(service).markSending(message);
        verify(service).markPermanentlyFailed(same(lease), eq("UNKNOWN_TOPIC: Unregistered"));
        verifyNoMoreInteractions(service);
        verifyNoInteractions(reader, transport);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void badJsonOrNullReaderResultDoesNotReachTransport(boolean readerThrows) {
        var message = message(1, TOPIC);
        var lease = claim(message);
        batch(message);
        if (readerThrows) {
            when(reader.read(JSON, Payload.class))
                    .thenThrow(new InvalidOutboxPayloadException(Payload.class.getName(), null));
        } else {
            when(reader.read(JSON, Payload.class)).thenReturn(null);
        }
        when(service.markPermanentlyFailed(same(lease), eq("INVALID_PAYLOAD: " + TOPIC)))
                .thenReturn(true);

        assertThat(relay.runOnce()).isEqualTo(new RelayRunResult(1, 1, 0, 0, 1, 0, 0, 0));
        var order = inOrder(service, reader);
        order.verify(service).loadPendingBatch(BATCH_SIZE);
        order.verify(service).markSending(message);
        order.verify(reader).read(JSON, Payload.class);
        order.verify(service).markPermanentlyFailed(same(lease), eq("INVALID_PAYLOAD: " + TOPIC));
        verifyNoMoreInteractions(service, reader);
        verifyNoInteractions(transport);
    }

    @ParameterizedTest
    @CsvSource({
        "SENT, LOST", "RETRYABLE, LOST", "PERMANENT, LOST",
        "SENT, DATABASE", "RETRYABLE, DATABASE", "PERMANENT, DATABASE",
        "SENT, BUG", "RETRYABLE, BUG", "PERMANENT, BUG",
        "RETRYABLE, UPDATED", "PERMANENT, UPDATED"
    })
    void completionOutcomeIsExclusiveAndNeverInvokesAnotherStateUpdate(
            Delivery delivery, Write write) {
        var message = message(1, TOPIC);
        var lease = claim(message);
        batch(message);
        when(reader.read(JSON, Payload.class)).thenReturn(payload);
        if (delivery == Delivery.RETRYABLE) {
            doThrow(new OutboxSendException("unconfirmed")).when(transport).send(TOPIC, payload);
        } else if (delivery == Delivery.PERMANENT) {
            doThrow(new OutboxPermanentSendException("rejected"))
                    .when(transport)
                    .send(TOPIC, payload);
        }
        var bug = new IllegalStateException("program error");
        switch (write) {
            case LOST -> when(update(service, delivery, lease)).thenReturn(false);
            case DATABASE ->
                    when(update(service, delivery, lease))
                            .thenThrow(
                                    new OutboxPersistenceException(
                                            "completion", new IllegalStateException()));
            case BUG -> when(update(service, delivery, lease)).thenThrow(bug);
            case UPDATED -> when(update(service, delivery, lease)).thenReturn(true);
        }

        if (write == Write.BUG) {
            assertThatThrownBy(relay::runOnce).isSameAs(bug);
        } else {
            RelayRunResult expected =
                    switch (write) {
                        case LOST -> new RelayRunResult(1, 1, 0, 0, 0, 0, 1, 0);
                        case DATABASE -> new RelayRunResult(1, 1, 0, 0, 0, 0, 0, 1);
                        case UPDATED ->
                                delivery == Delivery.RETRYABLE
                                        ? new RelayRunResult(1, 1, 0, 1, 0, 0, 0, 0)
                                        : new RelayRunResult(1, 1, 0, 0, 1, 0, 0, 0);
                        case BUG -> throw new AssertionError("Handled above");
                    };
            assertThat(relay.runOnce()).isEqualTo(expected);
        }
        var order = inOrder(service, reader, transport);
        order.verify(service).loadPendingBatch(BATCH_SIZE);
        order.verify(service).markSending(message);
        order.verify(reader).read(JSON, Payload.class);
        order.verify(transport).send(TOPIC, payload);
        update(order.verify(service), delivery, lease);
        verifyNoMoreInteractions(service, reader, transport);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void loadAndClaimPersistenceFailuresPropagateWithoutAResult(boolean duringClaim) {
        var message = message(1, TOPIC);
        var failure =
                new OutboxPersistenceException(
                        duringClaim ? "markSending" : "loadPendingBatch",
                        new IllegalStateException("DB down"));
        if (duringClaim) {
            batch(message, message(2, TOPIC));
            when(service.markSending(message)).thenThrow(failure);
        } else {
            when(service.loadPendingBatch(BATCH_SIZE)).thenThrow(failure);
        }

        assertThatThrownBy(relay::runOnce).isSameAs(failure);
        verify(service).loadPendingBatch(BATCH_SIZE);
        if (duringClaim) {
            verify(service).markSending(message);
        }
        verifyNoMoreInteractions(service);
        verifyNoInteractions(reader, transport);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void readerAndTransportProgrammingErrorsPropagateWithoutCompletingOrClaimingTheNextRow(
            boolean inTransport) {
        var first = message(1, TOPIC);
        var next = message(2, TOPIC);
        claim(first);
        batch(first, next);
        var bug = new NullPointerException("program bug");
        if (inTransport) {
            when(reader.read(JSON, Payload.class)).thenReturn(payload);
            doThrow(bug).when(transport).send(TOPIC, payload);
        } else {
            when(reader.read(JSON, Payload.class)).thenThrow(bug);
        }
        assertThatThrownBy(relay::runOnce).isSameAs(bug);
        verify(service).loadPendingBatch(BATCH_SIZE);
        verify(service).markSending(first);
        verifyNoMoreInteractions(service);
        if (!inTransport) {
            verifyNoInteractions(transport);
        }
    }

    @Test
    void aPreviouslyInterruptedWorkerDoesNotLoadAnyRows() {
        Thread.currentThread().interrupt();
        try {
            assertThatThrownBy(relay::runOnce).isInstanceOf(CancellationException.class);
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
            verifyNoInteractions(service, reader, transport);
        } finally {
            Thread.interrupted();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void interruptionDuringSendAbortsWithoutUpdatingTheLeaseOrProcessingMoreRows(boolean wrapped) {
        var first = message(1, TOPIC);
        var next = message(2, TOPIC);
        claim(first);
        batch(first, next);
        when(reader.read(JSON, Payload.class)).thenReturn(payload);
        var failure = new OutboxSendException("interrupted", new InterruptedException());
        doAnswer(
                        call -> {
                            if (wrapped) {
                                throw failure;
                            }
                            Thread.currentThread().interrupt();
                            return null;
                        })
                .when(transport)
                .send(TOPIC, payload);

        try {
            var thrown = assertThatThrownBy(relay::runOnce);
            if (wrapped) {
                thrown.isSameAs(failure);
            } else {
                thrown.isInstanceOf(CancellationException.class);
            }
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
            verify(service).loadPendingBatch(BATCH_SIZE);
            verify(service).markSending(first);
            verifyNoMoreInteractions(service);
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void continuesAfterPermanentFailuresAndConservesAllMixedBatchCounts() {
        var unknown = message(1, "unknown");
        var retry = message(2, TOPIC);
        var lost = message(3, TOPIC);
        var dbError = message(4, TOPIC);
        var skipped = message(5, TOPIC);
        var sent = message(6, TOPIC);
        var unknownLease = claim(unknown);
        var retryLease = claim(retry);
        var lostLease = claim(lost);
        var dbLease = claim(dbError);
        when(service.markSending(skipped)).thenReturn(Optional.empty());
        var sentLease = claim(sent);
        batch(unknown, retry, lost, dbError, skipped, sent);
        when(reader.read(JSON, Payload.class)).thenReturn(payload);
        doThrow(new OutboxSendException("busy")).doNothing().when(transport).send(TOPIC, payload);
        when(service.markPermanentlyFailed(same(unknownLease), eq("UNKNOWN_TOPIC: unknown")))
                .thenReturn(true);
        when(service.markFailed(same(retryLease), eq("RETRYABLE_SEND_FAILURE: busy")))
                .thenReturn(true);
        when(service.markSent(same(lostLease))).thenReturn(false);
        when(service.markSent(same(dbLease)))
                .thenThrow(new OutboxPersistenceException("markSent", null));
        when(service.markSent(same(sentLease))).thenReturn(true);

        var result = relay.runOnce();
        assertThat(result).isEqualTo(new RelayRunResult(6, 5, 1, 1, 1, 1, 1, 1));
        assertThat(result.hasActivity()).isTrue();
        var order = inOrder(service, transport);
        order.verify(service)
                .markPermanentlyFailed(same(unknownLease), eq("UNKNOWN_TOPIC: unknown"));
        order.verify(transport).send(TOPIC, payload);
        order.verify(service).markFailed(same(retryLease), eq("RETRYABLE_SEND_FAILURE: busy"));
        order.verify(service).markSent(same(lostLease));
        order.verify(service).markSent(same(dbLease));
        order.verify(service).markSending(skipped);
        order.verify(service).markSent(same(sentLease));
    }

    @Test
    void rejectsAResultThatDoubleCountsAClaimOrOmitsASkippedRow() {
        assertThatThrownBy(() -> new RelayRunResult(1, 1, 1, 1, 0, 0, 0, 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new RelayRunResult(2, 1, 1, 0, 0, 0, 0, 0))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private void batch(OutboxMessage... messages) {
        when(service.loadPendingBatch(BATCH_SIZE)).thenReturn(List.of(messages));
    }

    private OutboxLease claim(OutboxMessage message) {
        var lease = new OutboxLease(message.getId(), DUE.plusSeconds(120), message.getRetryCount());
        when(service.markSending(same(message))).thenReturn(Optional.of(lease));
        return lease;
    }

    private static boolean update(OutboxService service, Delivery delivery, OutboxLease lease) {
        return switch (delivery) {
            case SENT -> service.markSent(same(lease));
            case RETRYABLE ->
                    service.markFailed(same(lease), eq("RETRYABLE_SEND_FAILURE: unconfirmed"));
            case PERMANENT ->
                    service.markPermanentlyFailed(
                            same(lease), eq("PERMANENT_SEND_FAILURE: rejected"));
        };
    }

    private static OutboxMessage message(long id, String topic) {
        var message = new OutboxMessage();
        message.setId(id);
        message.setStatus(OutboxStatus.PENDING.getCode());
        message.setNextRetryAt(DUE);
        message.setRetryCount(0);
        message.setTopic(topic);
        message.setPayloadJson(JSON);
        return message;
    }

    private enum Delivery {
        SENT,
        RETRYABLE,
        PERMANENT
    }

    private enum Write {
        LOST,
        DATABASE,
        BUG,
        UPDATED
    }

    private record Payload(int amount) {}
}

package com.ecommerce.common.outbox;

import lombok.extern.slf4j.Slf4j;

import java.util.EnumMap;
import java.util.Objects;
import java.util.function.BooleanSupplier;

@Slf4j
public final class DefaultOutboxRelay implements OutboxRelay {

    private final OutboxService service;
    private final TopicRegistry registry;
    private final OutboxPayloadReader reader;
    private final OutboxTransport transport;
    private final int batchSize;

    public DefaultOutboxRelay(
            OutboxService service,
            TopicRegistry registry,
            OutboxPayloadReader reader,
            OutboxTransport transport,
            int batchSize) {
        if (batchSize < 1) {
            throw new IllegalArgumentException("outbox batch size must be >= 1");
        }
        this.service = Objects.requireNonNull(service, "service");
        this.registry = Objects.requireNonNull(registry, "registry");
        this.reader = Objects.requireNonNull(reader, "reader");
        this.transport = Objects.requireNonNull(transport, "transport");
        this.batchSize = batchSize;
    }

    @Override
    public RelayRunResult runOnce() {
        OutboxInterruption.check();
        try {
            var batch = service.loadPendingBatch(batchSize);
            var outcomes = new EnumMap<Outcome, Integer>(Outcome.class);
            for (OutboxMessage message : batch) {
                OutboxInterruption.check();
                outcomes.merge(process(message), 1, Integer::sum);
            }
            OutboxInterruption.check();
            int skipped = outcomes.getOrDefault(Outcome.SKIPPED, 0);
            return new RelayRunResult(
                    batch.size(),
                    batch.size() - skipped,
                    outcomes.getOrDefault(Outcome.SENT, 0),
                    outcomes.getOrDefault(Outcome.RETRYABLE_FAILED, 0),
                    outcomes.getOrDefault(Outcome.PERMANENTLY_FAILED, 0),
                    skipped,
                    outcomes.getOrDefault(Outcome.LEASE_LOST, 0),
                    outcomes.getOrDefault(Outcome.STATE_UPDATE_ERROR, 0));
        } catch (RuntimeException failure) {
            OutboxInterruption.restore(failure);
            throw failure;
        }
    }

    private Outcome process(OutboxMessage message) {
        var claim = service.markSending(message);
        OutboxInterruption.check();
        if (claim.isEmpty()) {
            return Outcome.SKIPPED;
        }
        OutboxLease lease = claim.get();
        String topic = message.getTopic();
        var descriptor = registry.find(topic);
        OutboxInterruption.check();
        if (descriptor.isEmpty()) {
            return failPermanently(message, lease, OutboxFailureKind.UNKNOWN_TOPIC, topic);
        }
        Class<?> payloadType = descriptor.get().payloadType();
        Object payload;
        try {
            payload = reader.read(message.getPayloadJson(), payloadType);
            if (payload == null) {
                throw new InvalidOutboxPayloadException(payloadType.getName(), null);
            }
        } catch (InvalidOutboxPayloadException invalid) {
            if (OutboxInterruption.restore(invalid)) {
                throw invalid;
            }
            return failPermanently(message, lease, OutboxFailureKind.INVALID_PAYLOAD, topic);
        }
        OutboxInterruption.check();

        try {
            transport.send(topic, payload);
        } catch (OutboxPermanentSendException failure) {
            if (OutboxInterruption.restore(failure)) {
                throw failure;
            }
            return failPermanently(
                    message, lease, OutboxFailureKind.PERMANENT_SEND_FAILURE, failure.getMessage());
        } catch (OutboxSendException failure) {
            if (OutboxInterruption.restore(failure)) {
                throw failure;
            }
            return complete(
                    message,
                    lease,
                    Outcome.RETRYABLE_FAILED,
                    () ->
                            service.markFailed(
                                    lease,
                                    OutboxFailureKind.RETRYABLE_SEND_FAILURE.format(
                                            failure.getMessage())));
        }

        return complete(message, lease, Outcome.SENT, () -> service.markSent(lease));
    }

    private Outcome failPermanently(
            OutboxMessage message, OutboxLease lease, OutboxFailureKind kind, String detail) {
        Outcome outcome =
                complete(
                        message,
                        lease,
                        Outcome.PERMANENTLY_FAILED,
                        () -> service.markPermanentlyFailed(lease, kind.format(detail)));
        if (outcome == Outcome.PERMANENTLY_FAILED) {
            log.warn(
                    "Outbox permanent failure: kind={}, id={}, topic={}, aggregateType={},"
                        + " aggregateId={}",
                    kind,
                    lease.messageId(),
                    message.getTopic(),
                    message.getAggregateType(),
                    message.getAggregateId());
        }
        return outcome;
    }

    private Outcome complete(
            OutboxMessage message, OutboxLease lease, Outcome success, BooleanSupplier update) {
        OutboxInterruption.check();
        try {
            if (update.getAsBoolean()) {
                return success;
            }
            log.warn(
                    "Outbox completion lost lease: outcome={}, id={}, topic={}, leaseUntil={}",
                    success,
                    lease.messageId(),
                    message.getTopic(),
                    lease.leaseUntil());
            return Outcome.LEASE_LOST;
        } catch (OutboxPersistenceException failure) {
            if (OutboxInterruption.restore(failure)) {
                throw failure;
            }
            log.error(
                    "Outbox completion persistence failure: outcome={}, id={}, topic={},"
                        + " leaseUntil={}, operation={}",
                    success,
                    lease.messageId(),
                    message.getTopic(),
                    lease.leaseUntil(),
                    failure.getOperation());
            return Outcome.STATE_UPDATE_ERROR;
        }
    }

    private enum Outcome {
        SKIPPED,
        SENT,
        RETRYABLE_FAILED,
        PERMANENTLY_FAILED,
        LEASE_LOST,
        STATE_UPDATE_ERROR
    }
}

package com.ecommerce.notification.service.impl;

import com.ecommerce.common.dto.MerchantApprovedMessage;
import com.ecommerce.notification.channel.NotificationChannel;
import com.ecommerce.notification.dto.request.SendNotificationRequest;
import com.ecommerce.notification.entity.MerchantApprovalNotification;
import com.ecommerce.notification.entity.MerchantApprovalNotification.Status;
import com.ecommerce.notification.service.NotificationService;
import com.ecommerce.notification.service.impl.MerchantApprovalTransactions.Claim;
import com.ecommerce.notification.service.impl.MerchantApprovalTransactions.Outcome;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CancellationException;

@Service
@Transactional(propagation = Propagation.NEVER)
public class MerchantApprovalNotifications {
    public enum RecoveryReason {
        READY_AFTER_ROLLBACK,
        READY_AFTER_PROCESS_STOP
    }

    private static final Logger log = LoggerFactory.getLogger(MerchantApprovalNotifications.class);
    private final MerchantApprovalTransactions transactions;
    private final NotificationService legacy;
    private final List<NotificationChannel> channels;
    private final boolean strict;

    public MerchantApprovalNotifications(
            MerchantApprovalTransactions transactions,
            NotificationService legacy,
            List<NotificationChannel> channels,
            @Value("${notification.merchant-approval.strict:false}") boolean strict) {
        this.transactions = transactions;
        this.legacy = legacy;
        this.channels = channels;
        this.strict = strict;
    }

    public void receive(MerchantApprovedMessage message) {
        checkInterrupted();
        String event = message.getApprovalEventId();
        if (event == null) {
            if (strict) {
                log.warn("Merchant approval rejected: code=APPROVAL_ID_MISSING");
                throw new IllegalArgumentException("APPROVAL_ID_MISSING");
            }
            var request = new SendNotificationRequest();
            request.setParams(parameters(message));
            legacy.send(MerchantApprovalTransactions.PURPOSE, null, request);
            return;
        }

        MerchantApprovedMessage.requireApprovalEventId(event);
        Long merchant = message.getMerchantId();
        if (merchant == null || merchant <= 0)
            throw new IllegalArgumentException("INVALID_MERCHANT_ID");
        MerchantApprovalNotification row;
        try {
            row = transactions.prepare(event, merchant, parameters(message));
        } catch (DuplicateKeyException duplicate) {
            // The insert transaction has rolled back before reading the winner.
            row = transactions.find(event);
            if (row == null) throw duplicate;
        }
        if (!merchant.equals(row.getMerchantId())) {
            log.warn("Merchant approval rejected: code=APPROVAL_IDENTITY_CONFLICT event={}", event);
            throw new IllegalArgumentException("APPROVAL_IDENTITY_CONFLICT");
        }
        deliver(row, "rocketmq", "DELIVERY");
    }

    /**
     * Internal operation for a trusted operator. No web mapping or automatic retry is registered.
     */
    public void recoverReady(String event, String operator, RecoveryReason reason) {
        checkInterrupted();
        MerchantApprovedMessage.requireApprovalEventId(event);
        if (operator == null
                || !operator.matches("[A-Za-z0-9_.:@-]{1,80}")
                || operator.equals("rocketmq")) {
            throw new IllegalArgumentException("Invalid recovery operator");
        }
        Objects.requireNonNull(reason, "recovery reason");
        var row = transactions.find(event);
        if (row == null) {
            log.warn(
                    "Approval recovery event={} actor={} reason={} result=NOT_FOUND",
                    event,
                    operator,
                    reason);
            throw new IllegalArgumentException("Approval event not found");
        }
        deliver(row, operator, reason.name());
    }

    private void deliver(MerchantApprovalNotification row, String actor, String reason) {
        if (row.getStatus() != Status.READY) {
            if (!actor.equals("rocketmq")
                    || row.getStatus() == Status.SENDING
                    || row.getStatus() == Status.UNKNOWN) {
                log.info(
                        "Approval event={} actor={} reason={} transition={}->{} attempt={}",
                        row.getApprovalEventId(),
                        actor,
                        reason,
                        row.getStatus(),
                        row.getStatus(),
                        row.getAttemptId());
            }
            return;
        }

        checkInterrupted();
        Claim claim;
        try {
            claim = transactions.claim(row, actor, reason);
        } catch (RuntimeException failure) {
            // A lost commit response does not prove ownership can safely execute the channel.
            var observed = observeAfterFailure(row.getApprovalEventId(), failure);
            log.warn(
                    "Approval claim failed: event={} actor={} reason={} observed={} attempt={}",
                    row.getApprovalEventId(),
                    actor,
                    reason,
                    observed == null ? null : observed.getStatus(),
                    observed == null ? null : observed.getAttemptId());
            throw failure;
        }
        if (claim == null) {
            var winner = transactions.find(row.getApprovalEventId());
            if (winner == null || winner.getStatus() == Status.READY) {
                throw new IllegalStateException("Approval claim has no durable resolution");
            }
            log.info(
                    "Approval event={} actor={} reason={} transition={}->{} attempt={}",
                    row.getApprovalEventId(),
                    actor,
                    reason,
                    row.getStatus(),
                    winner.getStatus(),
                    winner.getAttemptId());
            return;
        }
        log.info(
                "Approval event={} actor={} reason={} transition=READY->SENDING attempt={}",
                row.getApprovalEventId(),
                actor,
                reason,
                claim.attemptId());

        checkInterrupted();
        var outcome = send(claim);
        try {
            persistOutcome(row.getApprovalEventId(), claim, outcome);
            if (outcome.status() == Status.UNKNOWN) {
                log.warn(
                        "Approval channel outcome unknown: event={} attempt={}",
                        row.getApprovalEventId(),
                        claim.attemptId());
            }
        } finally {
            checkInterrupted();
        }
    }

    private Outcome send(Claim claim) {
        try {
            for (NotificationChannel channel : channels) {
                if (channel.getType().equals(claim.log().getType())) {
                    checkInterrupted();
                    channel.send(claim.log());
                    return new Outcome(Status.SENT, 1, null, null, LocalDateTime.now());
                }
            }
            return new Outcome(
                    Status.FAILED,
                    2,
                    "NO_MATCHING_CHANNEL",
                    "No matching channel: " + claim.log().getType(),
                    null);
        } catch (RuntimeException failure) {
            boolean interrupted = restoreInterrupt(failure);
            if (!interrupted && failure instanceof NotificationChannel.DefinitelyNotSentException) {
                return new Outcome(Status.FAILED, 2, "CHANNEL_NOT_SENT", "CHANNEL_NOT_SENT", null);
            }
            return new Outcome(
                    Status.UNKNOWN, 0, "CHANNEL_OUTCOME_UNKNOWN", "CHANNEL_OUTCOME_UNKNOWN", null);
        }
    }

    private void persistOutcome(String event, Claim claim, Outcome outcome) {
        try {
            if (transactions.finish(claim, outcome)) return;
        } catch (RuntimeException failure) {
            var current = observeAfterFailure(event, failure);
            if (recorded(current, claim, outcome.status())) return;
            if (current == null
                    || !Objects.equals(current.getAttemptId(), claim.attemptId())
                    || current.getStatus() != Status.SENDING) throw failure;
            try {
                if (transactions.finish(claim, outcome)) return;
            } catch (RuntimeException retryFailure) {
                if (recorded(observeAfterFailure(event, retryFailure), claim, outcome.status()))
                    return;
                if (retryFailure != failure) failure.addSuppressed(retryFailure);
                throw failure;
            }
        }
        if (recorded(transactions.find(event), claim, outcome.status())) return;
        log.warn("Approval completion CAS rejected: event={} attempt={}", event, claim.attemptId());
        throw new IllegalStateException("Approval completion lost its attempt");
    }

    private MerchantApprovalNotification observeAfterFailure(
            String event, RuntimeException failure) {
        try {
            return transactions.find(event);
        } catch (RuntimeException readFailure) {
            if (readFailure != failure) failure.addSuppressed(readFailure);
            return null;
        }
    }

    private static boolean recorded(MerchantApprovalNotification row, Claim claim, Status outcome) {
        return row != null
                && Objects.equals(row.getAttemptId(), claim.attemptId())
                && row.getStatus() == outcome;
    }

    private static Map<String, String> parameters(MerchantApprovedMessage message) {
        return Map.of(
                "merchantId",
                String.valueOf(message.getMerchantId()),
                "merchantName",
                message.getMerchantName());
    }

    private static boolean restoreInterrupt(Throwable error) {
        var seen = Collections.newSetFromMap(new IdentityHashMap<Throwable, Boolean>());
        for (Throwable current = error;
                current != null && seen.add(current);
                current = current.getCause()) {
            if (current instanceof InterruptedException) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        return Thread.currentThread().isInterrupted();
    }

    private static void checkInterrupted() {
        if (Thread.currentThread().isInterrupted())
            throw new CancellationException("Approval notification interrupted");
    }
}

package com.ecommerce.notification.service.impl;

import static com.ecommerce.notification.service.impl.NotificationPilot.EVENT;
import static com.ecommerce.notification.service.impl.NotificationPilot.MERCHANT;

import static org.assertj.core.api.Assertions.*;
import static org.awaitility.Awaitility.await;

import static java.util.concurrent.TimeUnit.SECONDS;

import com.ecommerce.common.dto.MerchantApprovedMessage;
import com.ecommerce.notification.channel.NotificationChannel;
import com.ecommerce.notification.controller.AdminNotificationController;
import com.ecommerce.notification.controller.NotificationController;
import com.ecommerce.notification.dto.request.SendNotificationRequest;
import com.ecommerce.notification.entity.NotificationTemplate;
import com.ecommerce.notification.service.NotificationService;

import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

class MerchantApprovalNotificationIT {
    static final Class<?>[] CONFIG = {
        MerchantApprovalNotifications.class, MerchantApprovalTransactions.class
    };

    @Test
    void sameEventKeepsSnapshotAndDeduplicatesAcrossRestart() throws Exception {
        try (var pilot = new NotificationPilot()) {
            var trace = new NotificationSqlTrace();
            start(pilot, trace);
            pilot.template(101, 1, "APP_PUSH", "Approval {merchantName}");
            pilot.template(102, 1, "APP_PUSH", "Other {merchantId}");
            pilot.channel.behavior =
                    ignored -> {
                        assertThat(TransactionSynchronizationManager.isActualTransactionActive())
                                .isFalse();
                        assertThat(pilot.status(EVENT)).isEqualTo("SENDING");
                        assertThat(
                                        pilot.number(
                                                "SELECT COUNT(*) FROM notification_log WHERE"
                                                        + " status=0"))
                                .isEqualTo(1);
                        assertThat(
                                        pilot.number(
                                                "SELECT COUNT(*) FROM"
                                                        + " merchant_approval_notification WHERE"
                                                        + " attempt_id IS NOT NULL"))
                                .isEqualTo(1);
                    };
            pilot.consumer().onMessage(event());
            pilot.jdbc.update("UPDATE notification_template SET title='Changed' WHERE status=1");
            start(pilot, trace);
            pilot.consumer()
                    .onMessage(new MerchantApprovedMessage(MERCHANT, "changed-name", EVENT));
            assertThat(pilot.status(EVENT)).isEqualTo("SENT");
            assertThat(pilot.channel.calls).hasSize(1);
            var sent = pilot.channel.calls.getFirst();
            assertThat(sent.getTitle()).isIn("Approval synthetic", "Other " + MERCHANT);
            assertThat(sent.getContent()).isEqualTo("Welcome " + MERCHANT + " synthetic");
            assertThat(pilot.number("SELECT COUNT(*) FROM notification_log WHERE status=1"))
                    .isEqualTo(1);
            assertThat(trace.writes).allMatch(NotificationSqlTrace.Write::transaction);
            assertThat(trace.writes.stream().filter(NotificationSqlTrace.Write::claim))
                    .singleElement()
                    .satisfies(write -> assertThat(write.rows()).isEqualTo(1));
        }
    }

    @Test
    void distinctEventsCanNotifyTheSameMerchantAndConflictingIdentityCannotSend() throws Exception {
        try (var pilot = new NotificationPilot()) {
            start(pilot, null);
            pilot.template(101, 1, "APP_PUSH", "Approval");
            pilot.consumer().onMessage(event());
            pilot.consumer()
                    .onMessage(
                            new MerchantApprovedMessage(MERCHANT, "synthetic", "9007199254740996"));
            pilot.consumer()
                    .onMessage(
                            new MerchantApprovedMessage(MERCHANT + 1, "other", "9007199254740997"));
            assertThatThrownBy(
                            () ->
                                    pilot.consumer()
                                            .onMessage(
                                                    new MerchantApprovedMessage(
                                                            MERCHANT + 1, "other", EVENT)))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("APPROVAL_IDENTITY_CONFLICT");
            assertThat(pilot.channel.calls).hasSize(3);
            assertThat(
                            pilot.number(
                                    "SELECT COUNT(*) FROM merchant_approval_notification WHERE"
                                            + " status='SENT'"))
                    .isEqualTo(3);
            assertThat(pilot.number("SELECT COUNT(*) FROM notification_log WHERE status=1"))
                    .isEqualTo(3);
        }
    }

    @Test
    void missingOrDisabledTemplateIsSkippedEvenAfterEnabling() throws Exception {
        try (var pilot = new NotificationPilot()) {
            start(pilot, null);
            pilot.consumer().onMessage(event());
            pilot.template(101, 0, "APP_PUSH", "Approval");
            var disabled = new MerchantApprovedMessage(MERCHANT, "synthetic", "9007199254740996");
            pilot.consumer().onMessage(disabled);
            pilot.jdbc.update("UPDATE notification_template SET status=1");
            pilot.consumer().onMessage(event());
            pilot.consumer().onMessage(disabled);
            assertThat(
                            pilot.number(
                                    "SELECT COUNT(*) FROM merchant_approval_notification WHERE"
                                            + " status='SKIPPED'"))
                    .isEqualTo(2);
            assertThat(pilot.number("SELECT COUNT(*) FROM notification_log")).isZero();
            assertThat(pilot.channel.calls).isEmpty();
        }
    }

    @Test
    void explicitlyNotSentAndMissingChannelAreFailed() throws Exception {
        try (var pilot = new NotificationPilot()) {
            start(pilot, null);
            pilot.template(101, 1, "EMAIL", "Approval");
            pilot.consumer().onMessage(event());
            assertThat(pilot.channel.calls).isEmpty();
            assertThat(
                            pilot.jdbc.queryForObject(
                                    "SELECT error_msg FROM notification_log", String.class))
                    .isEqualTo("No matching channel: EMAIL");
            pilot.jdbc.update("UPDATE notification_template SET type='APP_PUSH'");
            pilot.channel.behavior =
                    ignored -> {
                        throw new NotificationChannel.DefinitelyNotSentException("no send");
                    };
            var second = new MerchantApprovedMessage(MERCHANT, "synthetic", "9007199254740996");
            pilot.consumer().onMessage(second);
            pilot.consumer().onMessage(second);
            assertThat(pilot.channel.calls).hasSize(1);
            assertThat(pilot.number("SELECT COUNT(*) FROM notification_log WHERE status=2"))
                    .isEqualTo(2);
            assertThat(
                            pilot.number(
                                    "SELECT COUNT(*) FROM merchant_approval_notification WHERE"
                                            + " status='FAILED'"))
                    .isEqualTo(2);
        }
    }

    @Test
    void ambiguousChannelFailureNeverResendsEvenThroughRecovery() throws Exception {
        try (var pilot = new NotificationPilot()) {
            start(pilot, null);
            pilot.template(101, 1, "APP_PUSH", "Approval");
            pilot.channel.behavior =
                    ignored -> {
                        throw new IllegalStateException("side effect performed, reply lost");
                    };
            pilot.consumer().onMessage(event());
            assertThat(pilot.status(EVENT)).isEqualTo("UNKNOWN");
            assertThat(
                            pilot.jdbc.queryForObject(
                                    "SELECT error_msg FROM notification_log", String.class))
                    .isEqualTo("CHANNEL_OUTCOME_UNKNOWN");
            pilot.consumer().onMessage(event());
            pilot.operations()
                    .recoverReady(
                            EVENT,
                            "operator-1",
                            MerchantApprovalNotifications.RecoveryReason.READY_AFTER_PROCESS_STOP);
            assertThat(pilot.channel.calls).hasSize(1);
            assertThat(pilot.number("SELECT COUNT(*) FROM notification_log WHERE status=0"))
                    .isEqualTo(1);
        }
    }

    @Test
    void interruptionsPreserveThreadFlagAndDoNotRedeliverChannel() throws Exception {
        try (var pilot = new NotificationPilot()) {
            start(pilot, null);
            pilot.template(101, 1, "APP_PUSH", "Approval");
            pilot.channel.behavior =
                    ignored -> {
                        throw new IllegalStateException(new InterruptedException());
                    };
            try {
                assertThatThrownBy(() -> pilot.consumer().onMessage(event()))
                        .isInstanceOf(CancellationException.class);
                assertThat(Thread.currentThread().isInterrupted()).isTrue();
            } finally {
                Thread.interrupted();
            }
            assertThat(pilot.status(EVENT)).isIn("UNKNOWN", "SENDING");
            pilot.consumer().onMessage(event());
            assertThat(pilot.channel.calls).hasSize(1);
        }
    }

    @Test
    void uniqueConstraintAndClaimSerializeTwoIndependentConsumers() throws Exception {
        try (var pilot = new NotificationPilot();
                var workers =
                        Executors.newFixedThreadPool(
                                2, Thread.ofPlatform().name("approval-", 1).factory())) {
            var trace = new NotificationSqlTrace();
            start(pilot, trace);
            pilot.template(101, 1, "APP_PUSH", "Approval");
            var blocker = new AtomicLong();
            var requester = new AtomicLong();
            var inserted = new CountDownLatch(1);
            var trying = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            trace.after =
                    write -> {
                        if (write.insertLedger() && blocker.compareAndSet(0, write.connection())) {
                            inserted.countDown();
                            assertThat(release.await(12, SECONDS)).isTrue();
                        }
                    };
            trace.before =
                    write -> {
                        if (write.insertLedger() && blocker.get() != 0) {
                            requester.set(write.connection());
                            trying.countDown();
                        }
                    };
            var first = workers.submit(() -> pilot.consumer().onMessage(event()));
            try {
                assertThat(inserted.await(8, SECONDS)).isTrue();
                var second = workers.submit(() -> pilot.consumer().onMessage(event()));
                assertThat(trying.await(8, SECONDS)).isTrue();
                assertThat(requester.get()).isNotEqualTo(blocker.get());
                await().atMost(Duration.ofSeconds(6))
                        .untilAsserted(
                                () ->
                                        assertThat(
                                                        pilot.jdbc.queryForObject(
                                                                "CALL merchant_pilot_guard.match_innodb_wait(?,?)",
                                                                Integer.class,
                                                                requester.get(),
                                                                blocker.get()))
                                                .isOne());
                System.out.printf(
                        "APPROVAL_LOCK matched requester=%d blocker=%d%n",
                        requester.get(), blocker.get());
                release.countDown();
                second.get(10, SECONDS);
                first.get(10, SECONDS);
            } finally {
                release.countDown();
            }
            assertThat(pilot.channel.calls).hasSize(1);
            assertThat(pilot.number("SELECT COUNT(*) FROM merchant_approval_notification")).isOne();
            assertThat(pilot.number("SELECT COUNT(*) FROM notification_log WHERE status=1"))
                    .isOne();
            assertThat(trace.writes.stream().filter(write -> write.claim() && write.rows() == 1))
                    .hasSize(1);
        }
    }

    @Test
    void failedInsertRollsBackThenRedeliveryCanNotify() throws Exception {
        try (var pilot = new NotificationPilot()) {
            var trace = new NotificationSqlTrace();
            start(pilot, trace);
            pilot.template(101, 1, "APP_PUSH", "Approval");
            trace.after =
                    write -> {
                        if (write.insertLedger())
                            throw new IllegalStateException("rollback first transaction");
                    };
            assertThatThrownBy(() -> pilot.consumer().onMessage(event()))
                    .hasStackTraceContaining("rollback first transaction");
            assertThat(pilot.status(EVENT)).isNull();
            assertThat(pilot.channel.calls).isEmpty();
            trace.after = write -> {};
            pilot.consumer().onMessage(event());
            assertThat(pilot.status(EVENT)).isEqualTo("SENT");
        }
    }

    @Test
    void rollbackClaimKeepsReadyAndRecoveryUsesPersistedSnapshotAgainstRedelivery()
            throws Exception {
        try (var pilot = new NotificationPilot();
                var workers = Executors.newFixedThreadPool(2)) {
            var trace = new NotificationSqlTrace();
            start(pilot, trace);
            pilot.template(101, 1, "APP_PUSH", "Original {merchantName}");
            trace.after =
                    write -> {
                        if (write.claim()) throw new IllegalStateException("rollback claim");
                    };
            assertThatThrownBy(() -> pilot.consumer().onMessage(event()))
                    .hasStackTraceContaining("rollback claim");
            assertThat(pilot.status(EVENT)).isEqualTo("READY");
            assertThat(pilot.number("SELECT COUNT(*) FROM notification_log")).isZero();
            pilot.jdbc.update("UPDATE notification_template SET status=0, title='Changed'");
            var winningClaim = new CountDownLatch(1);
            var competingClaim = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            var holder = new AtomicLong();
            var waiter = new AtomicLong();
            trace.after =
                    write -> {
                        if (write.claim()
                                && write.rows() == 1
                                && holder.compareAndSet(0, write.connection())) {
                            winningClaim.countDown();
                            waitFor(release);
                        }
                    };
            trace.before =
                    write -> {
                        if (write.claim() && holder.get() != 0) {
                            waiter.set(write.connection());
                            competingClaim.countDown();
                        }
                    };
            var recovery =
                    workers.submit(
                            () ->
                                    pilot.operations()
                                            .recoverReady(
                                                    EVENT,
                                                    "operator-1",
                                                    MerchantApprovalNotifications.RecoveryReason
                                                            .READY_AFTER_ROLLBACK));
            try {
                assertThat(winningClaim.await(8, SECONDS)).isTrue();
                var duplicate = workers.submit(() -> pilot.consumer().onMessage(event()));
                assertThat(competingClaim.await(8, SECONDS)).isTrue();
                await().atMost(Duration.ofSeconds(6))
                        .untilAsserted(
                                () ->
                                        assertThat(
                                                        pilot.jdbc.queryForObject(
                                                                "CALL merchant_pilot_guard.match_innodb_wait(?,?)",
                                                                Integer.class,
                                                                waiter.get(),
                                                                holder.get()))
                                                .isOne());
                System.out.printf(
                        "APPROVAL_READY_LOCK matched requester=%d blocker=%d%n",
                        waiter.get(), holder.get());
                release.countDown();
                duplicate.get(8, SECONDS);
            } finally {
                release.countDown();
            }
            recovery.get(8, SECONDS);
            assertThat(trace.writes.stream().filter(write -> write.claim() && write.rows() == 0))
                    .hasSize(1);
            assertThat(pilot.channel.calls)
                    .singleElement()
                    .satisfies(call -> assertThat(call.getTitle()).isEqualTo("Original synthetic"));
            assertThat(
                            pilot.jdbc.queryForObject(
                                    "SELECT claimed_by FROM merchant_approval_notification",
                                    String.class))
                    .isEqualTo("operator-1");
            assertThat(
                            pilot.jdbc.queryForObject(
                                    "SELECT claim_reason FROM merchant_approval_notification",
                                    String.class))
                    .isEqualTo("READY_AFTER_ROLLBACK");
            assertThat(pilot.status(EVENT)).isEqualTo("SENT");
        }
    }

    @Test
    void durableReadySurvivesInterruptionBetweenTransactions() throws Exception {
        try (var pilot = new NotificationPilot()) {
            var trace = new NotificationSqlTrace();
            start(pilot, trace);
            pilot.template(101, 1, "APP_PUSH", "Approval");
            pilot.afterCommit =
                    () -> {
                        if (trace.lastWrite.get() != null
                                && trace.lastWrite
                                        .get()
                                        .startsWith("INSERT INTO merchant_approval_notification")) {
                            throw new IllegalStateException(
                                    "synthetic interruption after READY commit");
                        }
                    };
            assertThatThrownBy(() -> pilot.consumer().onMessage(event()))
                    .hasStackTraceContaining("synthetic interruption after READY commit");
            assertThat(pilot.status(EVENT)).isEqualTo("READY");
            assertThat(pilot.channel.calls).isEmpty();
            pilot.afterCommit = () -> {};
            start(pilot, trace);
            pilot.operations()
                    .recoverReady(
                            EVENT,
                            "operator-1",
                            MerchantApprovalNotifications.RecoveryReason.READY_AFTER_PROCESS_STOP);
            assertThat(pilot.status(EVENT)).isEqualTo("SENT");
            assertThat(pilot.channel.calls).hasSize(1);
        }
    }

    @Test
    void committedOutcomeIsRecognizedAfterLostCompletionAcknowledgement() throws Exception {
        try (var pilot = new NotificationPilot()) {
            var trace = new NotificationSqlTrace();
            start(pilot, trace);
            pilot.template(101, 1, "APP_PUSH", "Approval");
            var first = new AtomicBoolean(true);
            pilot.afterCommit =
                    () -> {
                        if (trace.lastWrite.get() != null
                                && trace.lastWrite.get().startsWith("UPDATE notification_log")
                                && first.getAndSet(false)) {
                            throw new IllegalStateException(
                                    "synthetic lost completion acknowledgement");
                        }
                    };
            pilot.consumer().onMessage(event());
            pilot.consumer().onMessage(event());
            assertThat(pilot.status(EVENT)).isEqualTo("SENT");
            assertThat(pilot.number("SELECT status FROM notification_log")).isOne();
            assertThat(trace.writes.stream().filter(NotificationSqlTrace.Write::finishLog))
                    .hasSize(1);
            assertThat(pilot.channel.calls).hasSize(1);
        }
    }

    @Test
    void uncertainCommitOfClaimAndStopBeforeChannelNeverTakeAnotherAttempt() throws Exception {
        for (boolean interrupt : new boolean[] {false, true}) {
            try (var pilot = new NotificationPilot()) {
                var trace = new NotificationSqlTrace();
                start(pilot, trace);
                pilot.template(101, 1, "APP_PUSH", "Approval");
                var first = new AtomicBoolean(true);
                pilot.afterCommit =
                        () -> {
                            String sql = trace.lastWrite.get();
                            if (sql != null
                                    && sql.startsWith("INSERT INTO notification_log")
                                    && first.getAndSet(false)) {
                                if (interrupt) Thread.currentThread().interrupt();
                                else
                                    throw new IllegalStateException(
                                            "claim committed; synthetic lost acknowledgement");
                            }
                        };
                try {
                    assertThatThrownBy(() -> pilot.consumer().onMessage(event()))
                            .hasStackTraceContaining(
                                    interrupt ? "interrupted" : "synthetic lost acknowledgement");
                } finally {
                    Thread.interrupted();
                }
                assertThat(pilot.status(EVENT)).isEqualTo("SENDING");
                pilot.jdbc.update(
                        "UPDATE merchant_approval_notification SET claimed_at='2025-01-01"
                                + " 00:00:00'");
                pilot.consumer().onMessage(event());
                pilot.operations()
                        .recoverReady(
                                EVENT,
                                "operator-1",
                                MerchantApprovalNotifications.RecoveryReason
                                        .READY_AFTER_PROCESS_STOP);
                assertThat(pilot.channel.calls).isEmpty();
                assertThat(pilot.number("SELECT COUNT(*) FROM notification_log WHERE status=0"))
                        .isEqualTo(1);
            }
        }
    }

    @Test
    void resultWriteRetriesOnlyTheSameAttemptAndBothRowsRollBackTogether() throws Exception {
        for (int injectedFailures : new int[] {1, 2}) {
            try (var pilot = new NotificationPilot()) {
                var trace = new NotificationSqlTrace();
                start(pilot, trace);
                pilot.template(101, 1, "APP_PUSH", "Approval");
                var remaining = new java.util.concurrent.atomic.AtomicInteger(injectedFailures);
                trace.after =
                        write -> {
                            if (write.finishLog() && remaining.getAndDecrement() > 0)
                                throw new IllegalStateException("rollback both result updates");
                        };
                if (injectedFailures == 1) pilot.consumer().onMessage(event());
                else
                    assertThatThrownBy(() -> pilot.consumer().onMessage(event()))
                            .hasStackTraceContaining("rollback both result updates");
                assertThat(pilot.status(EVENT))
                        .isEqualTo(injectedFailures == 1 ? "SENT" : "SENDING");
                assertThat(pilot.number("SELECT status FROM notification_log"))
                        .isEqualTo(injectedFailures == 1 ? 1 : 0);
                pilot.consumer().onMessage(event());
                assertThat(pilot.channel.calls).hasSize(1);
                assertThat(pilot.number("SELECT COUNT(*) FROM notification_log")).isOne();
                assertThat(
                                trace.writes.stream()
                                        .filter(write -> write.claim() && write.rows() == 1))
                        .hasSize(1);
                assertThat(trace.writes.stream().filter(NotificationSqlTrace.Write::finishLog))
                        .hasSize(2);
            }
        }
    }

    @Test
    void oldAttemptCannotCompleteAfterCompareAndSetReturnsZero() throws Exception {
        try (var pilot = new NotificationPilot()) {
            var trace = new NotificationSqlTrace();
            start(pilot, trace);
            pilot.template(101, 1, "APP_PUSH", "Approval");
            pilot.channel.behavior =
                    ignored ->
                            pilot.jdbc.update(
                                    "UPDATE merchant_approval_notification SET attempt_id=999");
            assertThatThrownBy(() -> pilot.consumer().onMessage(event()))
                    .hasMessage("Approval completion lost its attempt");
            assertThat(pilot.status(EVENT)).isEqualTo("SENDING");
            assertThat(pilot.number("SELECT status FROM notification_log")).isZero();
            assertThat(
                            trace.writes.stream()
                                    .filter(
                                            write ->
                                                    write.rows() == 0
                                                            && write.sql()
                                                                    .contains("attempt_id=?")))
                    .hasSize(1);
            assertThat(trace.writes.stream().filter(NotificationSqlTrace.Write::finishLog))
                    .isEmpty();
            pilot.consumer().onMessage(event());
            assertThat(pilot.channel.calls).hasSize(1);
        }
    }

    @Test
    void compatibilityAndStrictModeLeaveOtherEntrypointsIntact() throws Exception {
        try (var pilot = new NotificationPilot()) {
            start(pilot, null);
            pilot.template(101, 1, "APP_PUSH", "Approval {merchantName}");
            var legacy = new MerchantApprovedMessage(MERCHANT, "legacy");
            pilot.consumer().onMessage(legacy);
            pilot.consumer().onMessage(legacy);
            pilot.start(true, null, CONFIG);
            assertThatThrownBy(() -> pilot.consumer().onMessage(legacy))
                    .hasMessage("APPROVAL_ID_MISSING");
            assertThat(pilot.channel.calls).hasSize(2);
            assertThat(pilot.number("SELECT COUNT(*) FROM merchant_approval_notification"))
                    .isZero();
            var service = pilot.spring.getBean(NotificationService.class);
            var admin = new AdminNotificationController(service);
            var user = new NotificationController(service);
            var template = new NotificationTemplate();
            template.setTemplateCode("OTHER");
            template.setName("other");
            template.setTitle("Hello {target}");
            template.setContent("Message {target}");
            template.setType("APP_PUSH");
            template.setStatus(1);
            admin.createTemplate(template);
            var request = new SendNotificationRequest();
            request.setRecipient("synthetic-recipient");
            request.setParams(Map.of("target", "test"));
            assertThat(admin.send("OTHER", request).getData().getContent())
                    .isEqualTo("Message test");
            assertThat(service.send("OTHER", MERCHANT, request).getStatus()).isEqualTo(1);
            assertThat(user.myNotifications(MERCHANT).getData())
                    .singleElement()
                    .satisfies(
                            log -> assertThat(log.getRecipient()).isEqualTo("synthetic-recipient"));
            assertThat(service.send("MISSING", MERCHANT, request)).isNull();
            pilot.jdbc.update(
                    "UPDATE notification_template SET status=0 WHERE template_code='OTHER'");
            assertThat(service.send("OTHER", MERCHANT, request)).isNull();
            pilot.jdbc.update(
                    "UPDATE notification_template SET status=1 WHERE template_code='OTHER'");
            pilot.channel.behavior =
                    ignored -> {
                        throw new IllegalStateException("legacy failure");
                    };
            assertThat(service.send("OTHER", MERCHANT, request).getErrorMsg())
                    .isEqualTo("legacy failure");
            pilot.jdbc.update(
                    "UPDATE notification_template SET type='SMS' WHERE template_code='OTHER'");
            assertThat(service.send("OTHER", MERCHANT, request).getErrorMsg())
                    .isEqualTo("No matching channel: SMS");
            assertThat(pilot.number("SELECT COUNT(*) FROM merchant_approval_notification"))
                    .isZero();
        }
    }

    private static MerchantApprovedMessage event() {
        return new MerchantApprovedMessage(MERCHANT, "synthetic", EVENT);
    }

    private static void start(NotificationPilot pilot, NotificationSqlTrace trace)
            throws Exception {
        pilot.start(false, trace, CONFIG);
    }

    private static void waitFor(CountDownLatch gate) {
        try {
            assertThat(gate.await(10, SECONDS)).isTrue();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(interrupted);
        }
    }
}

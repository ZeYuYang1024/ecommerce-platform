package com.ecommerce.merchant.outbox;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.AppenderBase;

import com.ecommerce.common.dto.MerchantApprovedMessage;
import com.ecommerce.common.outbox.DefaultOutboxRelay;
import com.ecommerce.common.outbox.OutboxRelayAutoConfiguration;
import com.ecommerce.common.outbox.OutboxRelayScheduler;
import com.ecommerce.common.outbox.OutboxPersistenceException;
import com.ecommerce.common.dto.MerchantClosedMessage;
import com.ecommerce.common.outbox.OutboxService;
import com.ecommerce.outbox.rocketmq.RocketMQOutboxTransport;
import org.apache.rocketmq.remoting.exception.RemotingException;
import org.apache.rocketmq.client.producer.SendResult;
import org.apache.rocketmq.client.producer.SendStatus;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;
import org.springframework.boot.logging.LogFile;
import org.springframework.boot.logging.LoggingInitializationContext;
import org.springframework.boot.logging.LoggingSystem;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.messaging.MessagingException;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static com.ecommerce.merchant.outbox.MerchantPilot.APPROVED;
import static com.ecommerce.merchant.outbox.MerchantPilot.CLOSED;
import static com.ecommerce.merchant.outbox.MerchantPilot.SHOP_ID;
import static com.ecommerce.merchant.outbox.MerchantPilot.START;
import static com.ecommerce.merchant.outbox.MerchantPilot.SYNTHETIC_NAME;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;

@ExtendWith(OutputCaptureExtension.class)
class MerchantOutboxLogSafetyIT {
    private static final String EXCEPTION = "MERCHANT_B3_EXCEPTION_41";
    private static final String NESTED = "MERCHANT_B3_NESTED_72";
    private static final String PAYLOAD = "MERCHANT_B3_PAYLOAD_93";
    private static final String RAW_TOPIC = "MERCHANT_B3_UNREGISTERED_27";
    private static final String ERROR_SENTINEL = "MERCHANT_B3_UNRELATED_ERROR";

    @Test
    void realTimeoutsAndNestedExceptionsLeaveOnlySafeMerchantDiagnostics(
            CapturedOutput output, @TempDir Path directory) throws Exception {
        var environment = new StandardEnvironment();
        Path appLog = directory.resolve("merchant.log");
        Path clientRoot = directory.resolve("client");
        environment.getPropertySources().addFirst(
                new MapPropertySource("merchantLogTest", Map.of("logging.file.name", appLog.toString())));
        System.setProperty("rocketmq.log.root", clientRoot.toString());
        var logging = LoggingSystem.get(getClass().getClassLoader());
        logging.beforeInitialize();
        logging.initialize(new LoggingInitializationContext(environment), null, LogFile.get(environment));

        String auditId;
        String legacyError;
        String relayError;
        String nestedError;
        String rawSdkFileLog;
        try (var pilot = new MerchantPilot()) {
            var legacy = new MerchantOutboxPublisher(pilot.outbox, pilot.template, pilot.json, 20);
            var scheduler = scheduler(pilot, pilot.outbox, pilot.template);
            pilot.seedShop(SHOP_ID);
            pilot.audit(SHOP_ID, 1);
            auditId = pilot.jdbc.queryForObject(
                    "SELECT CAST(id AS CHAR) FROM merchant_audit WHERE merchant_id=?", String.class, SHOP_ID);
            var event = pilot.json.readValue(pilot.row(Long.toString(SHOP_ID), APPROVED).payload(), MerchantApprovedMessage.class);
            MerchantOutboxRelayIT.brokerCommand("pause");
            try {
                legacy.publishPendingMessages();
                var failed = pilot.row(Long.toString(SHOP_ID), APPROVED);
                assertFailed(failed, START.plusSeconds(5));
                legacyError = failed.error();
                pilot.outbox.enqueue("merchant", "log-probe-relay", APPROVED, event);
                scheduler.poll();
                var relay = pilot.row("log-probe-relay", APPROVED);
                assertFailed(relay, START.plusSeconds(5));
                relayError = relay.error();
            } finally {
                MerchantOutboxRelayIT.brokerCommand("unpause");
            }

            LoggerFactory.getLogger("merchant.test.unrelated").error(ERROR_SENTINEL);
            org.apache.rocketmq.logging.org.slf4j.LoggerFactory.getLogger("merchant.test.sdk")
                    .error(ERROR_SENTINEL);
            pilot.advance(5);
            scheduler.poll();
            assertThat(pilot.row(Long.toString(SHOP_ID), APPROVED).status()).isEqualTo(2);
            assertThat(pilot.row("log-probe-relay", APPROVED).status()).isEqualTo(2);
            assertThat(pilot.template.acks).containsOnly(org.apache.rocketmq.client.producer.SendStatus.SEND_OK).hasSize(2);

            var unsafe = mock(RocketMQTemplate.class);
            when(unsafe.syncSend(eq(APPROVED), any(MerchantApprovedMessage.class)))
                    .thenThrow(new MessagingException(EXCEPTION + "\n" + PAYLOAD, new RemotingException(NESTED)));
            pilot.outbox.enqueue("merchant", "log-probe-nested", APPROVED, event);
            new MerchantOutboxPublisher(pilot.outbox, unsafe, pilot.json, 20).publishPendingMessages();
            nestedError = pilot.row("log-probe-nested", APPROVED).error();

            pilot.audit(SHOP_ID, 3);
            legacy.publishPendingMessages();
            assertThat(pilot.row(Long.toString(SHOP_ID), CLOSED).status()).isEqualTo(2);
            assertThat(pilot.template.acks).containsOnly(SendStatus.SEND_OK).hasSize(3);
            assertDiagnosticAppenderFailure(() -> exerciseSafeFailures(pilot, legacy, event));
        } finally {
            var shaded = (org.apache.rocketmq.logging.ch.qos.logback.classic.LoggerContext)
                    org.apache.rocketmq.logging.org.slf4j.LoggerFactory.getILoggerFactory();
            shaded.stop();
            var standard = (ch.qos.logback.classic.LoggerContext) LoggerFactory.getILoggerFactory();
            standard.stop();
            System.clearProperty("rocketmq.log.root");
        }

        try (var files = Files.walk(directory)) {
            var clientLogs = files.filter(Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().startsWith("rocketmq_client")).toList();
            assertThat(clientLogs).isNotEmpty();
            var combined = new StringBuilder();
            for (var path : clientLogs) combined.append(Files.readString(path));
            rawSdkFileLog = combined.toString();
        }
        String app = Files.readString(appLog);
        String evidenceDirectory = System.getenv("MERCHANT_LOG_EVIDENCE_DIR");
        if (evidenceDirectory != null && !evidenceDirectory.isBlank()) {
            Path evidence = Path.of(evidenceDirectory);
            Files.createDirectories(evidence);
            Files.writeString(evidence.resolve("merchant-application.log"), app);
            Files.writeString(evidence.resolve("rocketmq-client.log"), rawSdkFileLog);
            Files.writeString(evidence.resolve("stdout.log"), output.getOut());
            Files.writeString(evidence.resolve("stderr.log"), output.getErr());
        }
        var deny = new String[] {SYNTHETIC_NAME, Long.toString(SHOP_ID), auditId, EXCEPTION, NESTED, PAYLOAD, RAW_TOPIC};
        assertThat(output.getAll() + app + rawSdkFileLog + legacyError + relayError + nestedError)
                .doesNotContain(deny);
        assertThat(output.getOut()).contains(ERROR_SENTINEL, "Outbox relay batch finished");
        assertThat(output.getErr()).doesNotContain(deny);
        assertThat(app).contains(ERROR_SENTINEL, "ROCKETMQ_SEND_EXCEPTION", "retryableFailed=1",
                "kind=UNKNOWN_TOPIC", "kind=INVALID_PAYLOAD", "operation=markSent", "stateUpdateErrors=1",
                "Unexpected outbox relay failure", "Outbox relay interrupted");
        assertThat(rawSdkFileLog).contains(ERROR_SENTINEL);
        assertThat(nestedError).isEqualTo("ROCKETMQ_SEND_EXCEPTION");
        assertThat(legacyError).isEqualTo("ROCKETMQ_SEND_EXCEPTION");
        assertThat(relayError).isEqualTo("RETRYABLE_SEND_FAILURE: RocketMQ send failed for topic merchant-approved");
        System.out.println("MERCHANT_LOG_SAFETY checked stdout, stderr, file, shaded asynchronous file and last_error");
    }

    private static void assertDiagnosticAppenderFailure(Runnable exercise) {
        var diagnostics = (Logger) LoggerFactory.getLogger("com.ecommerce.merchant.outbox.SafeOutboxDiagnostics");
        var writes = new AtomicInteger();
        var appender = new AppenderBase<ILoggingEvent>() {
            @Override
            protected void append(ILoggingEvent event) {
                writes.incrementAndGet();
                throw new IllegalStateException("controlled diagnostic appender failure");
            }
        };
        appender.setContext(diagnostics.getLoggerContext());
        appender.setName("pilot-failing-diagnostic-appender");
        appender.start();
        diagnostics.addAppender(appender);
        try {
            exercise.run();
            assertThat(writes.get()).isGreaterThanOrEqualTo(4);
        } finally {
            diagnostics.detachAppender(appender);
            appender.stop();
        }
    }

    private static void exerciseSafeFailures(
            MerchantPilot pilot, MerchantOutboxPublisher legacy, MerchantApprovedMessage event) {
        var unconfirmed = mock(RocketMQTemplate.class);
        var ack = new SendResult();
        ack.setSendStatus(SendStatus.FLUSH_DISK_TIMEOUT);
        when(unconfirmed.syncSend(eq(APPROVED), any(MerchantApprovedMessage.class))).thenReturn(ack);
        pilot.outbox.enqueue("merchant", "log-probe-non-ok", APPROVED, event);
        new MerchantOutboxPublisher(pilot.outbox, unconfirmed, pilot.json, 20).publishPendingMessages();
        assertThat(pilot.row("log-probe-non-ok", APPROVED).error())
                .isEqualTo("RocketMQ send unconfirmed: FLUSH_DISK_TIMEOUT");

        pilot.outbox.enqueue("merchant", "log-probe-legacy-bad", APPROVED, event);
        invalidPayload(pilot, "log-probe-legacy-bad");
        legacy.publishPendingMessages();
        assertThat(pilot.row("log-probe-legacy-bad", APPROVED).error()).isEqualTo("INVALID_PAYLOAD");

        var failing = spy(pilot.outbox);
        var persistence = new OutboxPersistenceException("markSent",
                new IllegalStateException(EXCEPTION + "\n" + PAYLOAD, new IllegalArgumentException(NESTED)));
        doThrow(persistence).when(failing).markSent(any());
        pilot.outbox.enqueue("merchant", "log-probe-db-legacy", APPROVED, event);
        var legacyFault = new MerchantOutboxPublisher(failing, pilot.template, pilot.json, 20);
        assertThatThrownBy(legacyFault::publishPendingMessages).isSameAs(persistence);
        org.springframework.scheduling.support.TaskUtils.LOG_AND_SUPPRESS_ERROR_HANDLER.handleError(persistence);
        assertThat(pilot.row("log-probe-db-legacy", APPROVED).status()).isEqualTo(1);

        pilot.outbox.enqueue("merchant", "log-probe-db-relay", APPROVED, event);
        scheduler(pilot, failing, pilot.template).poll();
        assertThat(pilot.row("log-probe-db-relay", APPROVED).status()).isEqualTo(1);

        var programError = mock(RocketMQTemplate.class);
        when(programError.syncSend(eq(APPROVED), any(MerchantApprovedMessage.class)))
                .thenThrow(new IllegalArgumentException(EXCEPTION));
        pilot.outbox.enqueue("merchant", "log-probe-program", APPROVED, event);
        scheduler(pilot, pilot.outbox, programError).poll();
        assertThat(pilot.row("log-probe-program", APPROVED).status()).isEqualTo(1);

        var interrupted = mock(RocketMQTemplate.class);
        when(interrupted.syncSend(eq(APPROVED), any(MerchantApprovedMessage.class)))
                .thenThrow(new MessagingException(EXCEPTION, new InterruptedException(NESTED)));
        pilot.outbox.enqueue("merchant", "log-probe-interrupted", APPROVED, event);
        try {
            scheduler(pilot, pilot.outbox, interrupted).poll();
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally {
            Thread.interrupted();
        }
        assertThat(pilot.row("log-probe-interrupted", APPROVED).status()).isEqualTo(1);

        // Remove the isolated fault fixtures before switching from the controllable clock to
        // the same system-clock service configured in the Merchant application.
        pilot.jdbc.update("DELETE FROM message_outbox");
        pilot.outbox.enqueue("merchant", Long.toString(SHOP_ID), RAW_TOPIC, new MerchantClosedMessage(SHOP_ID));
        pilot.outbox.enqueue("merchant", "log-probe-relay-bad", APPROVED, event);
        invalidPayload(pilot, "log-probe-relay-bad");
        scheduler(pilot, pilot.merchantRelayOutbox(), pilot.template).poll();
        assertThat(pilot.row(Long.toString(SHOP_ID), RAW_TOPIC).error()).isEqualTo("UNKNOWN_TOPIC: unregistered");
        assertThat(pilot.row("log-probe-relay-bad", APPROVED).error())
                .isEqualTo("INVALID_PAYLOAD: merchant-approved");
    }

    private static void invalidPayload(MerchantPilot pilot, String aggregate) {
        pilot.jdbc.update("UPDATE message_outbox SET payload_json=? WHERE aggregate_id=?",
                "{" + PAYLOAD + "\n" + EXCEPTION, aggregate);
    }

    private static void assertFailed(MerchantPilot.Row row, java.time.LocalDateTime next) {
        assertThat(row.status()).isEqualTo(3);
        assertThat(row.retry()).isOne();
        assertThat(row.due()).isEqualTo(next);
    }

    private static OutboxRelayScheduler scheduler(
            MerchantPilot pilot, OutboxService outbox, RocketMQTemplate template) {
        return new OutboxRelayScheduler(new DefaultOutboxRelay(
                outbox,
                new MerchantOutboxTopicsConfiguration().merchantOutboxTopics(),
                new OutboxRelayAutoConfiguration().outboxPayloadReader(pilot.json),
                new RocketMQOutboxTransport(template), 20));
    }
}

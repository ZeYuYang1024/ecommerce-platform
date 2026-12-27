package com.ecommerce.merchant.outbox;

import static com.ecommerce.merchant.outbox.MerchantPilot.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;

import static java.util.concurrent.TimeUnit.SECONDS;

import com.ecommerce.common.dto.MerchantApprovedMessage;
import com.ecommerce.common.dto.MerchantClosedMessage;
import com.ecommerce.common.outbox.OutboxAutoConfiguration;
import com.ecommerce.common.outbox.OutboxLease;
import com.ecommerce.common.outbox.OutboxMapper;
import com.ecommerce.common.outbox.OutboxPersistenceException;
import com.ecommerce.common.outbox.OutboxQuery;
import com.ecommerce.common.outbox.OutboxRelay;
import com.ecommerce.common.outbox.OutboxRelayAutoConfiguration;
import com.ecommerce.common.outbox.OutboxService;
import com.ecommerce.common.outbox.RelayRunResult;
import com.ecommerce.outbox.rocketmq.RocketMQOutboxAutoConfiguration;

import org.apache.rocketmq.client.producer.SendStatus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.MapPropertySource;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.ScheduledAnnotationBeanPostProcessor;

import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.atomic.AtomicReference;

@ExtendWith(OutputCaptureExtension.class)
class MerchantOutboxRelayIT {
    private static final String SHOP = Long.toString(SHOP_ID);

    @Test
    void realRelayDeliversBothAuditEventsUsingTheVersionedWire() throws Exception {
        try (var pilot = new MerchantPilot();
                var running = start(pilot, pilot.outbox, true)) {
            pilot.seedShop(SHOP_ID);
            pilot.audit(SHOP_ID, 1);
            pilot.audit(SHOP_ID, 3);
            for (String topic : List.of(APPROVED, CLOSED)) {
                var pending = pilot.row(SHOP, topic);
                assertThat(pending.status()).isZero();
                assertThat(pilot.json.readTree(pending.payload()))
                        .isEqualTo(pilot.auditContract(topic, "stored"));
            }

            assertThat(running.relay().runOnce())
                    .isEqualTo(new RelayRunResult(2, 2, 2, 0, 0, 0, 0, 0));

            var first = pilot.receive();
            var second = pilot.receive();
            assertThat(List.of(first.getTopic(), second.getTopic()))
                    .containsExactlyInAnyOrder(APPROVED, CLOSED);
            for (var msg : List.of(first, second)) {
                pilot.assertWire(msg, msg.getTopic(), pilot.auditContract(msg.getTopic(), "wire"));
                var sent = trace(pilot, SHOP, msg.getTopic());
                assertThat(sent.status()).isEqualTo(2);
                assertThat(sent.retry()).isZero();
                assertThat(sent.error()).isNull();
            }
            assertThat(pilot.template.acks).containsExactly(SendStatus.SEND_OK, SendStatus.SEND_OK);
        }
    }

    @Test
    void realBrokerPauseIsRetryableAndRecoverySendsAfterBackoff(CapturedOutput output)
            throws Exception {
        try (var pilot = new MerchantPilot();
                var running = start(pilot, pilot.outbox, true)) {
            pilot.seedShop(SHOP_ID);
            pilot.audit(SHOP_ID, 1);
            brokerCommand("pause");
            try {
                assertThat(running.relay().runOnce())
                        .isEqualTo(new RelayRunResult(1, 1, 0, 1, 0, 0, 0, 0));
                assertThat(pilot.template.acks).isEmpty();
                var failed = trace(pilot, SHOP, APPROVED);
                assertThat(failed.status()).isEqualTo(3);
                assertThat(failed.retry()).isEqualTo(1);
                assertThat(failed.error())
                        .isEqualTo(
                                "RETRYABLE_SEND_FAILURE: RocketMQ send failed for topic"
                                        + " merchant-approved");
                assertThat(failed.error()).doesNotContain(SYNTHETIC_NAME);
                assertThat(failed.due()).isEqualTo(START.plusSeconds(5));
                // Verify the inherited SDK log with a synthetic marker, before receiving any
                // payload.
                assertThat(output.getAll()).contains("syncSend failed", SYNTHETIC_NAME);
            } finally {
                brokerCommand("unpause");
            }

            pilot.advance(4);
            assertThat(running.relay().runOnce())
                    .isEqualTo(new RelayRunResult(0, 0, 0, 0, 0, 0, 0, 0));
            pilot.advance(1);
            assertThat(running.relay().runOnce())
                    .isEqualTo(new RelayRunResult(1, 1, 1, 0, 0, 0, 0, 0));
            pilot.assertWire(pilot.receive(), APPROVED, pilot.auditContract(APPROVED, "wire"));
            assertThat(pilot.template.acks).containsExactly(SendStatus.SEND_OK);
            var sent = trace(pilot, SHOP, APPROVED);
            assertThat(sent.status()).isEqualTo(2);
            assertThat(sent.retry()).isEqualTo(1);
            assertThat(sent.error()).isNull();
        }
    }

    @Test
    void poisonDoesNotBlockARealSendAndExhaustedRowsCanBeReset() throws Exception {
        try (var pilot = new MerchantPilot();
                var running = start(pilot, pilot.outbox, true)) {
            pilot.outbox.enqueue(
                    "merchant",
                    "unknown",
                    "unregistered-topic",
                    new MerchantClosedMessage(SHOP_ID));
            pilot.outbox.enqueue(
                    "merchant",
                    "bad-json",
                    APPROVED,
                    new MerchantApprovedMessage(SHOP_ID, SYNTHETIC_NAME));
            pilot.jdbc.update(
                    "UPDATE message_outbox SET payload_json=? WHERE aggregate_id='bad-json'", "{");
            pilot.seedShop(SHOP_ID);
            pilot.audit(SHOP_ID, 3);

            assertThat(running.relay().runOnce())
                    .isEqualTo(new RelayRunResult(3, 3, 1, 0, 2, 0, 0, 0));
            pilot.assertWire(pilot.receive(), CLOSED, pilot.frozen(CLOSED).get("wire"));
            assertThat(running.relay().runOnce().loaded()).isZero();
            var unknown = trace(pilot, "unknown", "unregistered-topic");
            var bad = trace(pilot, "bad-json", APPROVED);
            assertThat(unknown.status()).isEqualTo(3);
            assertThat(unknown.retry()).isEqualTo(20);
            assertThat(unknown.error()).isEqualTo("UNKNOWN_TOPIC: unregistered-topic");
            assertThat(bad.status()).isEqualTo(3);
            assertThat(bad.retry()).isEqualTo(20);
            assertThat(bad.error()).isEqualTo("INVALID_PAYLOAD: merchant-approved");

            assertThat(pilot.outbox.retryMessage(bad.id())).isTrue();
            var reset = trace(pilot, "bad-json", APPROVED);
            assertThat(reset.status()).isZero();
            assertThat(reset.error()).isNull();
            assertThat(reset.retry()).isZero();
            assertThat(reset.due()).isEqualTo(pilot.now());
            pilot.jdbc.update(
                    "UPDATE message_outbox SET payload_json=? WHERE id=?",
                    pilot.frozen(APPROVED).get("stored").toString(),
                    bad.id());
            assertThat(running.relay().runOnce().sent()).isEqualTo(1);
            pilot.assertWire(pilot.receive(), APPROVED, pilot.frozen(APPROVED).get("wire"));
            assertThat(pilot.outbox.retryMessage(pilot.row(SHOP, CLOSED).id())).isFalse();
            assertThatIllegalArgumentException()
                    .isThrownBy(
                            () ->
                                    pilot.outbox.retryBatch(
                                            new OutboxQuery("merchant", null, 2, null), 10));
            assertThat(trace(pilot, SHOP, CLOSED).status()).isEqualTo(2);
            assertThat(pilot.template.acks).containsExactly(SendStatus.SEND_OK, SendStatus.SEND_OK);
        }
    }

    @Test
    void injectedCompletionFailureAfterRealSendLeavesLeaseAndAllowsRedeliveryAtExpiry()
            throws Exception {
        try (var pilot = new MerchantPilot()) {
            var faulted = spy(pilot.newOutboxService());
            var previous = new AtomicReference<OutboxLease>();
            doAnswer(
                            call -> {
                                previous.set(call.getArgument(0));
                                throw new OutboxPersistenceException("markSent", null);
                            })
                    .when(faulted)
                    .markSent(any());
            pilot.seedShop(SHOP_ID);
            pilot.audit(SHOP_ID, 1);

            try (var first = start(pilot, faulted, true)) {
                assertThat(first.relay().runOnce())
                        .isEqualTo(new RelayRunResult(1, 1, 0, 0, 0, 0, 0, 1));
            }
            pilot.assertWire(pilot.receive(), APPROVED, pilot.auditContract(APPROVED, "wire"));
            var leased = trace(pilot, SHOP, APPROVED);
            assertThat(leased.status()).isEqualTo(1);
            assertThat(leased.retry()).isZero();
            assertThat(leased.error()).isNull();
            assertThat(leased.due()).isEqualTo(START.plusSeconds(120));
            verify(faulted, never()).markFailed(any(), any());

            try (var recovery = start(pilot, pilot.newOutboxService(), true)) {
                pilot.advance(119);
                assertThat(recovery.relay().runOnce().loaded()).isZero();
                assertThat(pilot.outbox.retryMessage(leased.id())).isFalse();
                pilot.advance(1);
                assertThat(recovery.relay().runOnce())
                        .isEqualTo(new RelayRunResult(1, 1, 1, 0, 0, 0, 0, 0));
            }
            pilot.assertWire(pilot.receive(), APPROVED, pilot.auditContract(APPROVED, "wire"));
            assertThat(pilot.template.acks).containsExactly(SendStatus.SEND_OK, SendStatus.SEND_OK);
            assertThat(pilot.outbox.markSent(previous.get())).isFalse();
            assertThat(pilot.outbox.markFailed(previous.get(), "old lease")).isFalse();
            assertThat(trace(pilot, SHOP, APPROVED).status()).isEqualTo(2);
        }
    }

    @Test
    void concurrentRelaysReadingTheSameRowHaveOneRealSendAndOneSkippedClaim() throws Exception {
        try (var pilot = new MerchantPilot()) {
            pilot.seedShop(SHOP_ID);
            pilot.audit(SHOP_ID, 3);
            var barrier = new CyclicBarrier(2);
            try (var first = start(pilot, synchronizedLoad(pilot, barrier), true);
                    var second = start(pilot, synchronizedLoad(pilot, barrier), true);
                    var workers = Executors.newFixedThreadPool(2)) {
                var left = workers.submit(first.relay()::runOnce);
                var right = workers.submit(second.relay()::runOnce);
                assertThat(List.of(left.get(15, SECONDS), right.get(15, SECONDS)))
                        .containsExactlyInAnyOrder(
                                new RelayRunResult(1, 1, 1, 0, 0, 0, 0, 0),
                                new RelayRunResult(1, 0, 0, 0, 0, 1, 0, 0));
            }
            pilot.assertWire(pilot.receive(), CLOSED, pilot.frozen(CLOSED).get("wire"));
            assertThat(pilot.template.acks).containsExactly(SendStatus.SEND_OK);
            pilot.assertNoMoreMessages();
            assertThat(trace(pilot, SHOP, CLOSED).status()).isEqualTo(2);
        }
    }

    @Test
    void closesOldSchedulerBeforeRelayThenRollsBackWithoutTouchingActiveLeases() throws Exception {
        try (var pilot = new MerchantPilot()) {
            pilot.outbox.enqueue("merchant", "old", CLOSED, new MerchantClosedMessage(SHOP_ID));
            try (var old = start(pilot, pilot.outbox, false)) {
                old.tick(MerchantOutboxPublisher.class);
                pilot.assertWire(pilot.receive(), CLOSED, pilot.frozen(CLOSED).get("wire"));
                assertThat(pilot.row("old", CLOSED).status()).isEqualTo(2);
            }

            for (String key : List.of("pending", "failed", "expired", "active")) {
                pilot.outbox.enqueue("merchant", key, CLOSED, new MerchantClosedMessage(SHOP_ID));
            }
            pilot.jdbc.update("UPDATE message_outbox SET status=3 WHERE aggregate_id='failed'");
            pilot.jdbc.update("UPDATE message_outbox SET status=1 WHERE aggregate_id='expired'");
            pilot.jdbc.update(
                    "UPDATE message_outbox SET status=1, next_retry_at=? WHERE"
                            + " aggregate_id='active'",
                    pilot.now().plusSeconds(60));

            try (var upgraded = start(pilot, pilot.outbox, true)) {
                upgraded.tick(com.ecommerce.common.outbox.OutboxRelayScheduler.class);
                for (int n = 0; n < 3; n++)
                    pilot.assertWire(pilot.receive(), CLOSED, pilot.frozen(CLOSED).get("wire"));
                for (String key : List.of("pending", "failed", "expired")) {
                    assertThat(trace(pilot, key, CLOSED).status()).isEqualTo(2);
                }
                var active = trace(pilot, "active", CLOSED);
                assertThat(active.status()).isEqualTo(1);
                assertThat(active.due()).isEqualTo(pilot.now().plusSeconds(60));
            }

            pilot.outbox.enqueue(
                    "merchant", "rollback", CLOSED, new MerchantClosedMessage(SHOP_ID));
            try (var rollback = start(pilot, pilot.outbox, false)) {
                rollback.tick(MerchantOutboxPublisher.class);
                pilot.assertWire(pilot.receive(), CLOSED, pilot.frozen(CLOSED).get("wire"));
                assertThat(trace(pilot, "rollback", CLOSED).status()).isEqualTo(2);
                assertThat(trace(pilot, "active", CLOSED).status()).isEqualTo(1);
            }
            assertThat(pilot.template.acks).hasSize(5).allMatch(ack -> ack == SendStatus.SEND_OK);
            pilot.assertNoMoreMessages();
        }
    }

    private static MerchantPilot.Row trace(MerchantPilot pilot, String key, String topic) {
        var row = pilot.row(key, topic);
        System.out.printf(
                "MERCHANT_PILOT_ROW aggregate=%s topic=%s status=%d retry=%d due=%s error=%s%n",
                key, topic, row.status(), row.retry(), row.due(), row.error());
        return row;
    }

    private static OutboxService synchronizedLoad(MerchantPilot pilot, CyclicBarrier barrier) {
        var service = spy(pilot.newOutboxService());
        doAnswer(
                        call -> {
                            Object snapshot = call.callRealMethod();
                            barrier.await(5, SECONDS);
                            return snapshot;
                        })
                .when(service)
                .loadPendingBatch(20);
        return service;
    }

    static void brokerCommand(String command) throws Exception {
        String broker = required("MERCHANT_PILOT_BROKER");
        String token = required("MERCHANT_PILOT_TOKEN");
        if (!token.matches("[a-f0-9]{48}")
                || !broker.equals("merchant-outbox-pilot-" + token.substring(0, 12) + "-broker")
                || !docker(
                                "inspect",
                                "--format",
                                "{{index .Config.Labels \"ecommerce.merchant-pilot\"}}",
                                broker)
                        .equals(token)) {
            throw new IllegalStateException("Broker does not belong to the pilot harness");
        }
        docker(command, broker);
        System.out.println("MERCHANT_PILOT_BROKER_FAULT " + command);
    }

    private static String docker(String... arguments) throws Exception {
        var command = new java.util.ArrayList<>(List.of("docker"));
        command.addAll(List.of(arguments));
        var process = new ProcessBuilder(command).redirectErrorStream(true).start();
        if (!process.waitFor(10, SECONDS)) {
            process.destroyForcibly();
            throw new IllegalStateException("Pilot Docker operation timed out");
        }
        String output =
                new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
        assertThat(process.exitValue()).as(output).isZero();
        return output;
    }

    @Test
    void legacyAndRelayPreserveOneEventIdentityAcrossRedeliveryAndDuplicateRows() throws Exception {
        try (var pilot = new MerchantPilot()) {
            var legacy = new MerchantOutboxPublisher(pilot.outbox, pilot.template, pilot.json, 20);

            pilot.outbox.enqueue(
                    "merchant",
                    "historical-old",
                    APPROVED,
                    new MerchantApprovedMessage(SHOP_ID, SYNTHETIC_NAME));
            assertThat(pilot.json.readTree(pilot.row("historical-old", APPROVED).payload()))
                    .isEqualTo(pilot.frozen(APPROVED).get("stored"));
            legacy.publishPendingMessages();
            pilot.assertWire(pilot.receive(), APPROVED, pilot.frozen(APPROVED).get("wire"));

            pilot.outbox.enqueue(
                    "merchant",
                    "historical-relay",
                    APPROVED,
                    new MerchantApprovedMessage(SHOP_ID, SYNTHETIC_NAME));
            try (var context = start(pilot, pilot.outbox, true)) {
                assertThat(context.relay().runOnce().sent()).isOne();
                pilot.assertWire(pilot.receive(), APPROVED, pilot.frozen(APPROVED).get("wire"));

                pilot.seedShop(SHOP_ID);
                pilot.audit(SHOP_ID, 1);
                var stored = pilot.row(SHOP, APPROVED);
                var originalEvent =
                        pilot.json.readValue(stored.payload(), MerchantApprovedMessage.class);
                var faulted = spy(pilot.newOutboxService());
                doAnswer(
                                call -> {
                                    throw new OutboxPersistenceException("markSent", null);
                                })
                        .when(faulted)
                        .markSent(any());
                var old = new MerchantOutboxPublisher(faulted, pilot.template, pilot.json, 20);
                org.assertj.core.api.Assertions.assertThatThrownBy(old::publishPendingMessages)
                        .isInstanceOf(OutboxPersistenceException.class);
                var first = pilot.receive();
                assertThat(pilot.row(SHOP, APPROVED).status()).isOne();

                pilot.advance(120);
                pilot.outbox.enqueue("merchant", "duplicate-approval", APPROVED, originalEvent);
                assertThat(context.relay().runOnce().sent()).isEqualTo(2);
                var second = pilot.receive();
                var third = pilot.receive();
                for (var message : List.of(first, second, third)) {
                    pilot.assertWire(message, APPROVED, pilot.auditContract(APPROVED, "wire"));
                }
                assertThat(List.of(first.getMsgId(), second.getMsgId(), third.getMsgId()))
                        .doesNotHaveDuplicates();
                assertThat(pilot.row(SHOP, APPROVED).id()).isEqualTo(stored.id());
                assertThat(pilot.row("duplicate-approval", APPROVED).id())
                        .isNotEqualTo(stored.id());
                assertThat(pilot.row(SHOP, APPROVED).status()).isEqualTo(2);
                assertThat(pilot.row("duplicate-approval", APPROVED).status()).isEqualTo(2);
                assertThat(pilot.template.acks)
                        .hasSize(5)
                        .allMatch(ack -> ack == SendStatus.SEND_OK);
            }
        }
    }

    static Running start(MerchantPilot pilot, OutboxService service, boolean relay) {
        var spring = new AnnotationConfigApplicationContext();
        var scheduler = mock(TaskScheduler.class);
        var task = mock(ScheduledFuture.class);
        doReturn(task)
                .when(scheduler)
                .scheduleWithFixedDelay(
                        any(Runnable.class), any(Instant.class), any(Duration.class));
        spring.getEnvironment()
                .getPropertySources()
                .addFirst(
                        new MapPropertySource(
                                "pilot",
                                Map.of(
                                        "outbox.enabled",
                                        "true",
                                        "outbox.relay.enabled",
                                        Boolean.toString(relay))));
        spring.getBeanFactory().registerSingleton("rocketMQTemplate", pilot.template);
        spring.registerBean(JsonMapper.class, () -> pilot.json);
        if (service == null) {
            spring.registerBean("outboxMapper", OutboxMapper.class, pilot::mapper);
            spring.register(RealOutboxPilot.class);
        } else {
            spring.registerBean(OutboxService.class, () -> service);
        }
        spring.registerBean(TaskScheduler.class, () -> scheduler);
        spring.register(
                MerchantOutboxPublisher.class,
                MerchantOutboxTopicsConfiguration.class,
                ScheduledPilot.class);
        spring.refresh();
        assertThat(spring.getBean(ScheduledAnnotationBeanPostProcessor.class).getScheduledTasks())
                .hasSize(1);
        return new Running(spring, task);
    }

    @Configuration(proxyBeanMethods = false)
    @ImportAutoConfiguration(OutboxAutoConfiguration.class)
    static class RealOutboxPilot {}

    @Configuration(proxyBeanMethods = false)
    @EnableScheduling
    @ImportAutoConfiguration({
        OutboxRelayAutoConfiguration.class,
        RocketMQOutboxAutoConfiguration.class
    })
    static class ScheduledPilot {}

    record Running(AnnotationConfigApplicationContext context, ScheduledFuture<?> scheduled)
            implements AutoCloseable {
        OutboxRelay relay() {
            return context.getBean(OutboxRelay.class);
        }

        void tick(Class<?> target) {
            var tasks =
                    context.getBean(ScheduledAnnotationBeanPostProcessor.class).getScheduledTasks();
            assertThat(context.getBeansOfType(target)).hasSize(1);
            tasks.iterator().next().getTask().getRunnable().run();
        }

        @Override
        public void close() {
            context.close();
            verify(scheduled, atLeastOnce()).cancel(anyBoolean());
        }
    }
}

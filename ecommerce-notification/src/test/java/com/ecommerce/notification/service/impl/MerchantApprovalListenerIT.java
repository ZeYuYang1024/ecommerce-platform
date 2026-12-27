package com.ecommerce.notification.service.impl;

import com.ecommerce.common.dto.MerchantApprovedMessage;
import com.ecommerce.notification.channel.AppPushChannel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.dao.DataAccessResourceFailureException;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static com.ecommerce.notification.service.impl.ApprovalListenerProbe.OK;
import static com.ecommerce.notification.service.impl.ApprovalListenerProbe.RETRY;
import static com.ecommerce.notification.service.impl.NotificationPilot.MERCHANT;
import static org.assertj.core.api.Assertions.assertThat;

@ExtendWith(OutputCaptureExtension.class)
class MerchantApprovalListenerIT {
    private static final String RETRY_EVENT = "9007199254800011";
    private static final String UNKNOWN_EVENT = "9007199254800012";
    private static final String NEW_EVENT = "9007199254800013";
    private static final String SENTINEL_EVENT = "9007199254800014";
    private static final String PAYLOAD_MARKER = "B4_CHANNEL_SYNTHETIC";
    private static final String TIMEOUT_MARKER = "B4_CHANNEL_EXCEPTION";
    private static final String POISON = "{\"B4_POISON_SYNTHETIC\":";

    @Test
    void realMerchantWireRetriesDlqAndRestartsKeepTheApprovalLedger(CapturedOutput output) throws Exception {
        var manifest = manifest();
        try (var pilot = new NotificationPilot(); var probe = new ApprovalListenerProbe(false)) {
            pilot.template(101, 1, "APP_PUSH", "Approval");
            start(pilot, probe, false, null);
            assertSourceWire(pilot, probe, manifest);
            assertBrokerRetryBeforeClaim(pilot, probe);
            assertHistoricalCompatibility(pilot, probe);
            assertUnknownAndSameGroupRestart(pilot, probe, manifest);
            assertStrictRejectionsAndPoison(pilot, probe, manifest);
            assertThat(output.getAll()).contains("convert failed. str:", "B4_POISON_SYNTHETIC");
            assertThat(output.getAll()).contains(com.ecommerce.notification.channel.AppPushChannel.class.getName(),
                    PAYLOAD_MARKER).doesNotContain(TIMEOUT_MARKER);
            assertThat(pilot.jdbc.queryForObject(
                    """
                    SELECT l.error_msg FROM notification_log l JOIN merchant_approval_notification a
                      ON a.notification_log_id=l.id WHERE a.approval_event_id=?
                    """, String.class, UNKNOWN_EVENT)).isEqualTo("CHANNEL_OUTCOME_UNKNOWN");
        }
    }

    private static void assertSourceWire(NotificationPilot pilot, ApprovalListenerProbe probe, Properties manifest)
            throws Exception {
        var deliveries = probe.take(4);
        assertThat(deliveries).extracting(ApprovalListenerProbe.Delivery::id)
                .containsExactlyInAnyOrder(manifest.getProperty("old.id"), manifest.getProperty("relay.id"),
                        manifest.getProperty("redelivery.id"), manifest.getProperty("secondRow.id"))
                .doesNotHaveDuplicates();
        assertThat(deliveries).extracting(ApprovalListenerProbe.Delivery::result).containsOnly(OK);
        assertThat(deliveries).extracting(ApprovalListenerProbe.Delivery::offset).containsExactlyInAnyOrder(0L, 1L, 2L, 3L);
        var json = JsonMapper.builder().build();
        assertThat(deliveries).allSatisfy(delivery -> {
            String key = List.of("old", "relay", "redelivery", "secondRow").stream()
                    .filter(candidate -> manifest.getProperty(candidate + ".id").equals(delivery.id()))
                    .findFirst().orElseThrow();
            assertThat(json.readTree(delivery.body()).get("approvalEventId").asString())
                    .isEqualTo(manifest.getProperty(key + ".event"));
        });
        probe.assertDrained();
        assertThat(pilot.channel.calls).hasSize(2);
        assertThat(pilot.number("SELECT COUNT(*) FROM merchant_approval_notification WHERE status='SENT'")).isEqualTo(2);
        assertThat(pilot.number("SELECT COUNT(*) FROM notification_log WHERE status=1")).isEqualTo(2);
    }

    private static void assertBrokerRetryBeforeClaim(NotificationPilot pilot, ApprovalListenerProbe probe)
            throws Exception {
        int channels = pilot.channel.calls.size();
        long offset = probe.offset();
        var trace = new NotificationSqlTrace();
        var writes = new AtomicInteger();
        var allowRetry = new CountDownLatch(1);
        trace.after = write -> {
            if (write.insertLedger()) {
                if (writes.incrementAndGet() == 1) {
                    throw new DataAccessResourceFailureException("controlled transactional insert fault");
                }
                if (!allowRetry.await(12, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("independent observer did not release the retry");
                }
            }
        };
        start(pilot, probe, false, trace);
        assertThat(probe.offset()).isEqualTo(offset);
        String id = probe.send(message(RETRY_EVENT, PAYLOAD_MARKER));
        try {
            var failure = probe.take();
            assertThat(failure.id()).isEqualTo(id);
            assertThat(failure.result()).isEqualTo(RETRY);
            assertThat(failure.retries()).isZero();
            assertThat(pilot.status(RETRY_EVENT)).isNull();
            assertThat(pilot.channel.calls).hasSize(channels);
        } finally {
            allowRetry.countDown();
        }
        var retry = probe.take();
        assertThat(retry.result()).isEqualTo(OK);
        assertThat(retry.retries()).isEqualTo(1);
        assertThat(retry.body()).contains(RETRY_EVENT);
        assertThat(writes.get()).isEqualTo(2);
        assertThat(pilot.status(RETRY_EVENT)).isEqualTo("SENT");
        assertThat(pilot.channel.calls).hasSize(channels + 1);
        probe.assertRetryTopicHasMessages();
        probe.assertDrained();
    }

    private static void assertHistoricalCompatibility(NotificationPilot pilot, ApprovalListenerProbe probe)
            throws Exception {
        String legacyWire = JsonMapper.builder().build().readTree(Files.readString(Path.of(
                System.getenv("MERCHANT_LISTENER_LEGACY_WIRE")))).get("wire").toString();
        int calls = pilot.channel.calls.size();
        int ledger = pilot.number("SELECT COUNT(*) FROM merchant_approval_notification");
        int successful = pilot.number("SELECT COUNT(*) FROM notification_log WHERE status=1");
        var ids = List.of(probe.send(legacyWire), probe.send(legacyWire));
        var seen = probe.take(2);
        assertThat(seen).extracting(ApprovalListenerProbe.Delivery::id).containsExactlyInAnyOrderElementsOf(ids);
        assertThat(seen).extracting(ApprovalListenerProbe.Delivery::result).containsOnly(OK);
        probe.assertDrained();
        assertThat(pilot.channel.calls).hasSize(calls + 2);
        assertThat(pilot.number("SELECT COUNT(*) FROM merchant_approval_notification")).isEqualTo(ledger);
        assertThat(pilot.number("SELECT COUNT(*) FROM notification_log WHERE status=1")).isEqualTo(successful + 2);
    }

    private static void assertUnknownAndSameGroupRestart(NotificationPilot pilot, ApprovalListenerProbe probe,
            Properties manifest) throws Exception {
        pilot.channel.behavior = log -> {
            new AppPushChannel().send(log); // The production channel is a logging implementation.
            if (log.getContent().contains(PAYLOAD_MARKER)) {
                throw new IllegalStateException(new SocketTimeoutException(TIMEOUT_MARKER));
            }
        };
        int calls = pilot.channel.calls.size();
        probe.send(message(UNKNOWN_EVENT, PAYLOAD_MARKER));
        assertThat(probe.take().result()).isEqualTo(OK);
        assertThat(pilot.status(UNKNOWN_EVENT)).isEqualTo("UNKNOWN");
        assertThat(pilot.channel.calls).hasSize(calls + 1);
        probe.assertDrained();
        long offset = probe.offset();
        start(pilot, probe, false, null);
        assertThat(probe.offset()).isEqualTo(offset);
        var ids = List.of(probe.send(message(UNKNOWN_EVENT, PAYLOAD_MARKER)),
                probe.send(message(manifest.getProperty("old.event"), "different snapshot")),
                probe.send(message(NEW_EVENT, "B4_NEW_CONTROL")));
        var seen = probe.take(3);
        assertThat(seen).extracting(ApprovalListenerProbe.Delivery::id).containsExactlyInAnyOrderElementsOf(ids);
        assertThat(seen).extracting(ApprovalListenerProbe.Delivery::result).containsOnly(OK);
        assertThat(pilot.channel.calls).hasSize(calls + 2);
        assertThat(pilot.status(UNKNOWN_EVENT)).isEqualTo("UNKNOWN");
        assertThat(pilot.status(NEW_EVENT)).isEqualTo("SENT");
        probe.assertDrained();
    }

    private static void assertStrictRejectionsAndPoison(NotificationPilot pilot, ApprovalListenerProbe probe,
            Properties manifest) throws Exception {
        int calls = pilot.channel.calls.size();
        start(pilot, probe, true, null);
        String missing = "{\"merchantId\":9007199254740993,\"merchantName\":\"B4_STRICT_MISSING\"}";
        String invalid = "{\"merchantId\":9007199254740993,\"approvalEventId\":\"B4_STRICT_INVALID\"}";
        String conflict = "{\"merchantId\":9007199254741010,\"merchantName\":\"B4_STRICT_CONFLICT\","
                + "\"approvalEventId\":\"" + manifest.getProperty("old.event") + "\"}";
        probe.send(missing);
        probe.send(invalid);
        probe.send(conflict);
        probe.send(POISON);
        String good = probe.send(message(SENTINEL_EVENT, "B4_AFTER_POISON"));
        var seen = probe.take(13);
        for (String body : List.of(missing, invalid, conflict, POISON)) {
            var rejected = seen.stream().filter(item -> item.body().equals(body)).toList();
            assertThat(rejected).extracting(ApprovalListenerProbe.Delivery::retries).containsExactly(0, 1, 2);
            assertThat(rejected).extracting(ApprovalListenerProbe.Delivery::result).containsOnly(RETRY);
        }
        assertThat(seen).filteredOn(item -> item.id().equals(good))
                .extracting(ApprovalListenerProbe.Delivery::result).containsExactly(OK);
        probe.assertDeadLetters(4);
        probe.assertDrained();
        assertThat(pilot.channel.calls).hasSize(calls + 1);
        assertThat(pilot.status(SENTINEL_EVENT)).isEqualTo("SENT");
        assertThat(pilot.jdbc.queryForObject(
                "SELECT merchant_id FROM merchant_approval_notification WHERE approval_event_id=?",
                Long.class, manifest.getProperty("old.event"))).isEqualTo(MERCHANT);
    }

    private static MerchantApprovedMessage message(String event, String name) {
        return new MerchantApprovedMessage(MERCHANT, name, event);
    }

    private static void start(NotificationPilot pilot, ApprovalListenerProbe probe, boolean strict,
                              NotificationSqlTrace trace) throws Exception {
        pilot.startWithListener(strict, trace, probe, MerchantApprovalNotificationIT.CONFIG);
        probe.awaitReady(pilot.spring);
    }

    private static Properties manifest() throws IOException {
        var properties = new Properties();
        try (var input = Files.newInputStream(Path.of(System.getenv("MERCHANT_LISTENER_MANIFEST")))) {
            properties.load(input);
        }
        return properties;
    }
}

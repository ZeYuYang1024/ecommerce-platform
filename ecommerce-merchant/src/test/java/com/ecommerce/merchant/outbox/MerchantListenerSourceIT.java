package com.ecommerce.merchant.outbox;

import com.ecommerce.common.dto.MerchantApprovedMessage;
import com.ecommerce.common.dto.MerchantClosedMessage;
import com.ecommerce.common.outbox.OutboxLease;
import com.ecommerce.common.outbox.OutboxPersistenceException;
import com.ecommerce.common.outbox.OutboxService;
import com.ecommerce.common.outbox.OutboxServiceImpl;
import com.ecommerce.common.outbox.RelayRunResult;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicReference;

import static com.ecommerce.merchant.outbox.MerchantPilot.APPROVED;
import static com.ecommerce.merchant.outbox.MerchantPilot.CLOSED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;

class MerchantListenerSourceIT {
    private static final long OLD_SHOP = 9007199254740993L;
    private static final long RELAY_SHOP = 9007199254740994L;

    @Test
    void publisherCutoverLeavesRealWireForTheFourDownstreamGroups() throws Exception {
        try (var pilot = new MerchantPilot()) {
            assertActualOutboxWiring(pilot);
            var manifest = new Properties();
            publishOld(pilot, manifest);
            publishRelayAndRecoverLease(pilot, manifest);
            rollbackToOld(pilot, manifest);
            assertThat(pilot.template.acks).hasSize(8);
            pilot.assertNoMoreMessages();
            writeManifest(manifest);
        }
    }

    private static void assertActualOutboxWiring(MerchantPilot pilot) {
        try (var old = MerchantOutboxRelayIT.start(pilot, null, false)) {
            var services = old.context().getBeansOfType(OutboxService.class);
            assertThat(services).containsOnlyKeys("outboxService");
            Object service = services.get("outboxService");
            assertThat(service).isExactlyInstanceOf(OutboxServiceImpl.class);
            assertThat(ReflectionTestUtils.getField(old.context().getBean(MerchantOutboxPublisher.class),
                    "outboxService")).isSameAs(service);
        }
        try (var relay = MerchantOutboxRelayIT.start(pilot, null, true)) {
            var services = relay.context().getBeansOfType(OutboxService.class);
            assertThat(services).containsOnlyKeys("merchantRelayOutboxService");
            Object service = services.get("merchantRelayOutboxService");
            assertThat(service).isInstanceOf(OutboxServiceImpl.class);
            assertThat(ReflectionTestUtils.getField(relay.relay(), "service")).isSameAs(service);
        }
    }

    private static void publishOld(MerchantPilot pilot, Properties manifest) throws Exception {
        pilot.seedShop(OLD_SHOP);
        pilot.audit(OLD_SHOP, 1);
        pilot.audit(OLD_SHOP, 3);
        try (var old = MerchantOutboxRelayIT.start(pilot, pilot.outbox, false)) {
            old.tick(MerchantOutboxPublisher.class);
            readApproval(pilot, OLD_SHOP, "old", manifest);
            readClosure(pilot, OLD_SHOP, "old", manifest);
        }
    }

    private static void publishRelayAndRecoverLease(MerchantPilot pilot, Properties manifest) throws Exception {
        pilot.seedShop(RELAY_SHOP);
        pilot.audit(RELAY_SHOP, 1);
        pilot.audit(RELAY_SHOP, 3);

        var faulted = spy(pilot.newOutboxService());
        var lease = new AtomicReference<OutboxLease>();
        long approvalRow = pilot.row(Long.toString(RELAY_SHOP), APPROVED).id();
        doAnswer(call -> {
            OutboxLease claimed = call.getArgument(0);
            if (claimed.messageId() == approvalRow) {
                lease.set(claimed);
                throw new OutboxPersistenceException("markSent", new IOException("piloted completion fault"));
            }
            return call.callRealMethod();
        }).when(faulted).markSent(any());

        try (var relay = MerchantOutboxRelayIT.start(pilot, faulted, true)) {
            assertThat(relay.relay().runOnce()).isEqualTo(new RelayRunResult(2, 2, 1, 0, 0, 0, 0, 1));
            readApproval(pilot, RELAY_SHOP, "relay", manifest);
            readClosure(pilot, RELAY_SHOP, "relay", manifest);
            verify(faulted, never()).markFailed(any(), any());
        }
        var inFlight = pilot.row(Long.toString(RELAY_SHOP), APPROVED);
        assertThat(inFlight.status()).isEqualTo(1);
        assertThat(inFlight.due()).isEqualTo(pilot.now().plusSeconds(120));
        assertThat(pilot.outbox.retryMessage(approvalRow)).isFalse();
        assertThat(pilot.outbox.retryMessage(pilot.row(Long.toString(OLD_SHOP), APPROVED).id())).isFalse();
        try (var relay = MerchantOutboxRelayIT.start(pilot, pilot.outbox, true)) {
            pilot.advance(119);
            assertThat(relay.relay().runOnce().loaded()).isZero();
            pilot.advance(1);
            assertThat(relay.relay().runOnce().sent()).isOne();
            readApproval(pilot, RELAY_SHOP, "redelivery", manifest);
        }
        assertThat(pilot.outbox.markSent(lease.get())).isFalse();
        assertThat(pilot.row(Long.toString(RELAY_SHOP), APPROVED).status()).isEqualTo(2);
    }

    private static void rollbackToOld(MerchantPilot pilot, Properties manifest) throws Exception {
        var stored = pilot.row(Long.toString(OLD_SHOP), APPROVED);
        var event = pilot.json.readValue(stored.payload(), MerchantApprovedMessage.class);
        pilot.outbox.enqueue("merchant", "second-approval-row", APPROVED, event);
        pilot.outbox.enqueue("merchant", "old-closure-copy", CLOSED, new MerchantClosedMessage(OLD_SHOP));
        pilot.outbox.enqueue("merchant", "relay-closure-copy", CLOSED, new MerchantClosedMessage(RELAY_SHOP));
        assertThat(pilot.row("second-approval-row", APPROVED).id()).isNotEqualTo(stored.id());
        try (var old = MerchantOutboxRelayIT.start(pilot, pilot.outbox, false)) {
            old.tick(MerchantOutboxPublisher.class);
            readApproval(pilot, OLD_SHOP, "secondRow", manifest);
            readClosure(pilot, OLD_SHOP, "oldCopy", manifest);
            readClosure(pilot, RELAY_SHOP, "relayCopy", manifest);
        }
        assertThat(pilot.row("second-approval-row", APPROVED).status()).isEqualTo(2);
        assertThat(pilot.jdbc.queryForObject("SELECT COUNT(*) FROM message_outbox WHERE status<>2", Integer.class))
                .isZero();
        assertThat(pilot.outbox.retryMessage(stored.id())).isFalse();
    }

    private static void readApproval(MerchantPilot pilot, long merchantId, String key, Properties manifest) throws Exception {
        var row = pilot.row(Long.toString(merchantId), APPROVED);
        String event = pilot.jdbc.queryForObject(
                "SELECT CAST(id AS CHAR) FROM merchant_audit WHERE merchant_id=? AND action=1",
                String.class, merchantId);
        var stored = pilot.json.readTree(row.payload());
        assertThat(stored.get("approvalEventId").asString()).isEqualTo(event);
        assertThat(stored.get("merchantId").asString()).isEqualTo(Long.toString(merchantId));
        var message = pilot.receiveTopic(APPROVED);
        var wire = pilot.json.readTree(message.getBody());
        assertThat(wire.get("approvalEventId").isString()).isTrue();
        assertThat(wire.get("approvalEventId").asString()).isEqualTo(event);
        assertThat(wire.get("merchantId").isNumber()).isTrue();
        assertThat(wire.get("merchantId").asLong()).isEqualTo(merchantId);
        assertThat(wire.get("merchantName").asString()).isEqualTo(MerchantPilot.SYNTHETIC_NAME);
        manifest.setProperty(key + ".id", message.getMsgId());
        manifest.setProperty(key + ".event", event);
    }

    private static void readClosure(MerchantPilot pilot, long merchantId, String key, Properties manifest)
            throws Exception {
        assertThat(pilot.jdbc.queryForObject("SELECT status FROM merchant WHERE id=?", Integer.class, merchantId))
                .isEqualTo(3);
        assertThat(pilot.jdbc.queryForObject(
                "SELECT COUNT(*) FROM merchant_audit WHERE merchant_id=? AND action=3", Integer.class, merchantId))
                .isOne();
        var stored = pilot.json.readTree(pilot.row(Long.toString(merchantId), CLOSED).payload());
        assertThat(stored.get("merchantId").asString()).isEqualTo(Long.toString(merchantId));
        var message = pilot.receiveTopic(CLOSED);
        assertThat(message.getTags()).isNullOrEmpty();
        assertThat(pilot.json.readTree(message.getBody()).get("merchantId").asLong()).isEqualTo(merchantId);
        manifest.setProperty(key + ".closedId", message.getMsgId());
    }

    private static void writeManifest(Properties manifest) throws IOException {
        try (var output = Files.newOutputStream(Path.of(MerchantPilot.required("MERCHANT_LISTENER_MANIFEST")))) {
            manifest.store(output, "IDs and wire captured by the isolated Merchant producer test");
        }
    }
}

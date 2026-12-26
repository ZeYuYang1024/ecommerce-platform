package com.ecommerce.merchant.outbox;

import static com.ecommerce.merchant.outbox.MerchantPilot.*;

import static org.assertj.core.api.Assertions.assertThat;

import org.apache.rocketmq.client.producer.SendStatus;
import org.junit.jupiter.api.Test;

class MerchantOutboxBaselineIT {
    @Test
    void oldPublisherEmitsTheStoredMerchantAuditContractsToARealBroker() throws Exception {
        try (var pilot = new MerchantPilot()) {
            pilot.seedShop(SHOP_ID);
            pilot.audit(SHOP_ID, 1);
            pilot.audit(SHOP_ID, 3);
            var approval = pilot.row(Long.toString(SHOP_ID), APPROVED);
            var closure = pilot.row(Long.toString(SHOP_ID), CLOSED);
            assertThat(approval.status()).isZero();
            assertThat(closure.status()).isZero();
            assertThat(pilot.template.getProducer().getSendMsgTimeout()).isEqualTo(3000);
            new MerchantOutboxPublisher(pilot.outbox, pilot.template, pilot.json, 20)
                    .publishPendingMessages();
            assertThat(pilot.template.acks).containsExactly(SendStatus.SEND_OK, SendStatus.SEND_OK);
            var first = pilot.receive();
            var second = pilot.receive();
            assertThat(first.getTopic()).isNotEqualTo(second.getTopic());
            for (var message : java.util.List.of(first, second)) {
                var row = APPROVED.equals(message.getTopic()) ? approval : closure;
                var stored = pilot.json.readTree(row.payload());
                var wire = pilot.json.readTree(message.getBody());
                var frozen = pilot.frozen(row.topic());
                assertThat(stored).isEqualTo(frozen.get("stored"));
                assertThat(wire).isEqualTo(frozen.get("wire"));
                assertThat(stored.get("merchantId").asString()).isEqualTo(Long.toString(SHOP_ID));
                assertThat(stored.get("merchantId").isString()).isTrue();
                assertThat(wire.get("merchantId").isIntegralNumber()).isTrue();
                assertThat(wire.get("merchantId").longValue()).isEqualTo(SHOP_ID);
                assertThat(message.getTags()).isNullOrEmpty();
                if (APPROVED.equals(row.topic())) {
                    assertThat(stored.get("merchantName").asString()).isEqualTo(SYNTHETIC_NAME);
                    assertThat(wire.get("merchantName").asString()).isEqualTo(SYNTHETIC_NAME);
                }
                System.out.printf("LEGACY_FROZEN %s %s %s%n", row.topic(), stored, wire);
                assertThat(pilot.row(Long.toString(SHOP_ID), row.topic()).status()).isEqualTo(2);
            }
        }
    }

    @Test
    void originalAuditAndOutboxAreAtomicOnCommitAndRollback() throws Exception {
        try (var pilot = new MerchantPilot()) {
            pilot.seedShop(SHOP_ID);
            pilot.transaction.executeWithoutResult(
                    status -> {
                        pilot.audit(SHOP_ID, 1);
                        assertThat(pilot.row(Long.toString(SHOP_ID), APPROVED).status()).isZero();
                        status.setRollbackOnly();
                    });
            assertThat(
                            pilot.jdbc.queryForObject(
                                    "SELECT status FROM merchant WHERE id=?",
                                    Integer.class,
                                    SHOP_ID))
                    .isZero();
            assertThat(
                            pilot.jdbc.queryForObject(
                                    "SELECT COUNT(*) FROM merchant_audit", Integer.class))
                    .isZero();
            assertThat(
                            pilot.jdbc.queryForObject(
                                    "SELECT COUNT(*) FROM message_outbox", Integer.class))
                    .isZero();
            pilot.audit(SHOP_ID, 1);
            assertThat(
                            pilot.jdbc.queryForObject(
                                    "SELECT status FROM merchant WHERE id=?",
                                    Integer.class,
                                    SHOP_ID))
                    .isEqualTo(1);
            assertThat(
                            pilot.jdbc.queryForObject(
                                    "SELECT COUNT(*) FROM merchant_audit", Integer.class))
                    .isEqualTo(1);
            assertThat(pilot.row(Long.toString(SHOP_ID), APPROVED).status()).isZero();
        }
    }
}

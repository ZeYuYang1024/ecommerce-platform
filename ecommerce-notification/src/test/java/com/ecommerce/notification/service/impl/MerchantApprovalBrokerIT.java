package com.ecommerce.notification.service.impl;

import static com.ecommerce.notification.service.impl.NotificationPilot.EVENT;
import static com.ecommerce.notification.service.impl.NotificationPilot.MERCHANT;
import static org.assertj.core.api.Assertions.assertThat;

import com.ecommerce.common.dto.MerchantApprovedMessage;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class MerchantApprovalBrokerIT {
    @Test
    void brokerDeliversTwoDifferentMessageIdsForOneApprovalToTheConsumerEntryPoint() throws Exception {
        try (var pilot = new NotificationPilot(); var broker = new ApprovalListenerProbe(true)) {
            pilot.startWithListener(true, null, broker, MerchantApprovalNotificationIT.CONFIG);
            broker.awaitReady(pilot.spring);
            pilot.template(101, 1, "APP_PUSH", "Approval");
            var message = new MerchantApprovedMessage(MERCHANT, "synthetic", EVENT);
            String first = broker.send(message);
            String second = broker.send(message);
            var received = broker.take(2);
            assertThat(received).extracting(ApprovalListenerProbe.Delivery::id)
                    .containsExactlyInAnyOrder(first, second).doesNotHaveDuplicates();
            assertThat(received).allSatisfy(delivery -> {
                assertThat(delivery.result()).isEqualTo(ApprovalListenerProbe.OK);
                assertThat(JsonMapper.builder().build().readTree(delivery.body()).get("approvalEventId").asString())
                        .isEqualTo(EVENT);
            });
            broker.assertDrained();
            assertThat(pilot.status(EVENT)).isEqualTo("SENT");
            assertThat(pilot.channel.calls).hasSize(1);
            assertThat(pilot.number("SELECT COUNT(*) FROM notification_log WHERE status=1")).isOne();
            assertThat(pilot.number("SELECT COUNT(*) FROM merchant_approval_notification")).isOne();
        }
    }
}

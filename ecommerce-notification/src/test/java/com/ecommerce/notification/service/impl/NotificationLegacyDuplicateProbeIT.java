package com.ecommerce.notification.service.impl;

import static org.assertj.core.api.Assertions.assertThat;

import com.ecommerce.common.dto.MerchantApprovedMessage;

import org.junit.jupiter.api.Test;

class NotificationLegacyDuplicateProbeIT {
    @Test
    void measuresDuplicateSideEffectsInTheHistoricalPath() throws Exception {
        try (var pilot = new NotificationPilot()) {
            pilot.start(false, null, MerchantApprovalNotificationIT.CONFIG);
            pilot.template(101, 1, "APP_PUSH", "Approval {merchantName}");
            var message = new MerchantApprovedMessage(NotificationPilot.MERCHANT, "synthetic");
            pilot.consumer().onMessage(message);
            pilot.consumer().onMessage(message);
            int committed = pilot.number("SELECT COUNT(*) FROM notification_log WHERE status=1");
            int called = pilot.channel.calls.size();
            System.out.printf(
                    "NOTIFICATION_LEGACY committed=%d channelCalls=%d%n", committed, called);
            assertThat(java.util.List.of(committed, called)).containsExactly(2, 2);
        }
    }
}

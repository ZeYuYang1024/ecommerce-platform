package com.ecommerce.notification.service.impl;

import static com.ecommerce.notification.service.impl.NotificationPilot.EVENT;
import static com.ecommerce.notification.service.impl.NotificationPilot.MERCHANT;

import static org.assertj.core.api.Assertions.assertThat;

import com.ecommerce.common.dto.MerchantApprovedMessage;

import org.apache.rocketmq.client.consumer.DefaultLitePullConsumer;
import org.apache.rocketmq.client.producer.DefaultMQProducer;
import org.apache.rocketmq.client.producer.SendStatus;
import org.apache.rocketmq.common.message.MessageExt;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.apache.rocketmq.spring.support.RocketMQMessageConverter;
import org.junit.jupiter.api.Test;
import org.springframework.messaging.support.MessageBuilder;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

class MerchantApprovalBrokerIT {
    @Test
    void brokerDeliversTwoDifferentMessageIdsForOneApprovalToTheConsumerEntryPoint()
            throws Exception {
        try (var pilot = new NotificationPilot()) {
            pilot.start(true, null, MerchantApprovalNotificationIT.CONFIG);
            pilot.template(101, 1, "APP_PUSH", "Approval");
            String nameserver = System.getenv("MERCHANT_PILOT_NAMESRV");
            assertThat(nameserver).matches("127\\.0\\.0\\.1:[0-9]+");
            String suffix = UUID.randomUUID().toString();
            var producer = new DefaultMQProducer("notification-pilot-send-" + suffix);
            var receiver = new DefaultLitePullConsumer("notification-pilot-read-" + suffix);
            producer.setNamesrvAddr(nameserver);
            receiver.setNamesrvAddr(nameserver);
            receiver.setAutoCommit(false);
            try {
                producer.start();
                receiver.start();
                var queues = new ArrayList<>(receiver.fetchMessageQueues("merchant-approved"));
                receiver.assign(queues);
                for (var queue : queues) receiver.seekToEnd(queue);
                var converter = new RocketMQMessageConverter().getMessageConverter();
                var template = new RocketMQTemplate();
                template.setProducer(producer);
                template.setMessageConverter(converter);
                var message = new MerchantApprovedMessage(MERCHANT, "synthetic", EVENT);
                assertThat(template.syncSend("merchant-approved", message).getSendStatus())
                        .isEqualTo(SendStatus.SEND_OK);
                assertThat(template.syncSend("merchant-approved", message).getSendStatus())
                        .isEqualTo(SendStatus.SEND_OK);
                List<MessageExt> received = new ArrayList<>();
                long deadline = System.nanoTime() + Duration.ofSeconds(12).toNanos();
                while (received.size() < 2 && System.nanoTime() < deadline) {
                    received.addAll(receiver.poll(500));
                }
                assertThat(received)
                        .hasSize(2)
                        .extracting(MessageExt::getMsgId)
                        .doesNotHaveDuplicates();
                for (var delivery : received) {
                    var body = new String(delivery.getBody(), StandardCharsets.UTF_8);
                    var decoded =
                            (MerchantApprovedMessage)
                                    converter.fromMessage(
                                            MessageBuilder.withPayload(body).build(),
                                            MerchantApprovedMessage.class);
                    assertThat(decoded).isNotNull();
                    assertThat(decoded.getApprovalEventId()).isEqualTo(EVENT);
                    System.out.printf(
                            "NOTIFICATION_BROKER event=%s msgId=%s%n", EVENT, delivery.getMsgId());
                    pilot.consumer().onMessage(decoded);
                }
                assertThat(pilot.status(EVENT)).isEqualTo("SENT");
                assertThat(pilot.channel.calls).hasSize(1);
                assertThat(pilot.number("SELECT COUNT(*) FROM notification_log WHERE status=1"))
                        .isOne();
            } finally {
                receiver.shutdown();
                producer.shutdown();
            }
        }
    }
}

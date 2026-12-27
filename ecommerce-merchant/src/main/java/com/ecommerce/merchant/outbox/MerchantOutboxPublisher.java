package com.ecommerce.merchant.outbox;

import com.ecommerce.common.dto.MerchantApprovedMessage;
import com.ecommerce.common.dto.MerchantClosedMessage;
import com.ecommerce.common.outbox.OutboxLease;
import com.ecommerce.common.outbox.OutboxMessage;
import com.ecommerce.common.outbox.OutboxService;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.client.producer.SendResult;
import org.apache.rocketmq.client.producer.SendStatus;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.util.Optional;
import java.util.concurrent.TimeUnit;

@Slf4j
@Component
@ConditionalOnProperty(name = "outbox.enabled", havingValue = "true")
@ConditionalOnProperty(name = "outbox.relay.enabled", havingValue = "false", matchIfMissing = true)
public class MerchantOutboxPublisher {

    private static final String MERCHANT_APPROVED_TOPIC = "merchant-approved";

    private final OutboxService outboxService;
    private final RocketMQTemplate rocketMQTemplate;
    private final JsonMapper jsonMapper;
    private final int batchSize;

    public MerchantOutboxPublisher(OutboxService outboxService, RocketMQTemplate rocketMQTemplate,
                                   JsonMapper jsonMapper,
                                   @Value("${outbox.publisher.batch-size:20}") int batchSize) {
        this.outboxService = outboxService;
        this.rocketMQTemplate = rocketMQTemplate;
        this.jsonMapper = jsonMapper;
        this.batchSize = batchSize;
    }

    @Scheduled(fixedDelayString = "${outbox.publisher.fixed-delay-ms:5000}")
    public void publishPendingMessages() {
        for (OutboxMessage message : outboxService.loadPendingBatch(batchSize)) {
            Class<?> type = switch (message.getTopic()) {
                case MERCHANT_APPROVED_TOPIC -> MerchantApprovedMessage.class;
                case MerchantClosedMessage.TOPIC -> MerchantClosedMessage.class;
                default -> null;
            };
            if (type == null) {
                continue;
            }
            Optional<OutboxLease> claim = outboxService.markSending(message);
            if (claim.isEmpty()) {
                continue;
            }
            OutboxLease lease = claim.get();
            long started = System.nanoTime();
            String failure;
            String exceptionType = "-";
            String operation = "readPayload";
            try {
                Object payload = jsonMapper.readValue(message.getPayloadJson(), type);
                operation = "syncSend";
                SendResult result = rocketMQTemplate.syncSend(message.getTopic(), payload);
                SendStatus status = result == null ? null : result.getSendStatus();
                failure = status == SendStatus.SEND_OK ? null : "RocketMQ send unconfirmed: " + status;
            } catch (RuntimeException ex) {
                exceptionType = ex.getClass().getName();
                failure = "readPayload".equals(operation) ? "INVALID_PAYLOAD" : "ROCKETMQ_SEND_EXCEPTION";
            }

            if (failure != null) {
                log.warn("Merchant outbox failed: operation={}, topic={}, id={}, retryCount={}, elapsedMs={},"
                                + " reason={}, exceptionType={}",
                        operation, message.getTopic(), lease.messageId(), lease.retryCount(),
                        TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started), failure, exceptionType);
                if (!outboxService.markFailed(lease, failure)) {
                    log.warn("Outbox failure update lost its lease, id={}", lease.messageId());
                }
                continue;
            }

            if (!outboxService.markSent(lease)) {
                log.warn("Outbox sent update lost its lease, id={}", lease.messageId());
            }
        }
    }
}

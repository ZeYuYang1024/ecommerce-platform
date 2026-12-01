package com.ecommerce.merchant.outbox;

import com.ecommerce.common.dto.MerchantApprovedMessage;
import com.ecommerce.common.dto.MerchantClosedMessage;
import com.ecommerce.common.outbox.OutboxMessage;
import com.ecommerce.common.outbox.OutboxService;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

@Slf4j
@Component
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
            if (type == null || !outboxService.markSending(message)) continue;
            try {
                Object payload = jsonMapper.readValue(message.getPayloadJson(), type);
                rocketMQTemplate.syncSend(message.getTopic(), payload);
                outboxService.markSent(message);
            } catch (RuntimeException ex) {
                log.warn("publish merchant outbox failed, id={}", message.getId(), ex);
                outboxService.markFailed(message, ex.getMessage());
            }
        }
    }
}

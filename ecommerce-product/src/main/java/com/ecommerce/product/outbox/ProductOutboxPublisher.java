package com.ecommerce.product.outbox;

import com.ecommerce.common.dto.ProductSearchSyncMessage;
import com.ecommerce.common.dto.ProductCreatedMessage;
import com.ecommerce.common.dto.ReviewCreatedMessage;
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
public class ProductOutboxPublisher {

    private static final String SEARCH_SYNC_TOPIC = "product-search-sync";

    private final OutboxService outboxService;
    private final RocketMQTemplate rocketMQTemplate;
    private final JsonMapper jsonMapper;
    private final int batchSize;

    public ProductOutboxPublisher(OutboxService outboxService, RocketMQTemplate rocketMQTemplate,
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
            if (!outboxService.markSending(message)) continue;
            try {
                Object payload = switch (message.getTopic()) {
                    case SEARCH_SYNC_TOPIC -> jsonMapper.readValue(
                            message.getPayloadJson(), ProductSearchSyncMessage.class);
                    case "review-created" -> jsonMapper.readValue(
                            message.getPayloadJson(), ReviewCreatedMessage.class);
                    case "product-created" -> jsonMapper.readValue(
                            message.getPayloadJson(), ProductCreatedMessage.class);
                    default -> throw new IllegalStateException("Unknown product outbox topic " + message.getTopic());
                };
                rocketMQTemplate.syncSend(message.getTopic(), payload);
                outboxService.markSent(message);
            } catch (RuntimeException ex) {
                log.warn("publish product outbox failed, id={}", message.getId(), ex);
                outboxService.markFailed(message, ex.getMessage());
            }
        }
    }
}

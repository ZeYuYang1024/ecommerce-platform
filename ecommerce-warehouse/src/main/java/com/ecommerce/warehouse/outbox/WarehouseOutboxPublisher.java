package com.ecommerce.warehouse.outbox;

import com.ecommerce.common.dto.OutboundShippedMessage;
import com.ecommerce.common.dto.WarehouseStockChangedMessage;
import com.ecommerce.common.outbox.OutboxLease;
import com.ecommerce.common.outbox.OutboxMessage;
import com.ecommerce.common.outbox.OutboxService;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.client.producer.SendResult;
import org.apache.rocketmq.client.producer.SendStatus;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.util.Optional;

@Slf4j
@Component
public class WarehouseOutboxPublisher {

    private final OutboxService outboxService;
    private final RocketMQTemplate rocketMQTemplate;
    private final JsonMapper jsonMapper;
    private final int batchSize;

    public WarehouseOutboxPublisher(OutboxService outboxService, RocketMQTemplate rocketMQTemplate,
                                    JsonMapper jsonMapper,
                                    @Value("${outbox.publisher.batch-size:50}") int batchSize) {
        this.outboxService = outboxService;
        this.rocketMQTemplate = rocketMQTemplate;
        this.jsonMapper = jsonMapper;
        this.batchSize = batchSize;
    }

    @Scheduled(fixedDelayString = "${outbox.publisher.fixed-delay-ms:5000}")
    public void publishPending() {
        for (OutboxMessage message : outboxService.loadPendingBatch(batchSize)) {
            Optional<OutboxLease> claim = outboxService.markSending(message);
            if (claim.isEmpty()) {
                continue;
            }
            OutboxLease lease = claim.get();
            String failure;
            try {
                Object payload = switch (message.getTopic()) {
                    case "outbound-shipped" -> jsonMapper.readValue(message.getPayloadJson(), OutboundShippedMessage.class);
                    case "warehouse-stock-changed" -> jsonMapper.readValue(message.getPayloadJson(), WarehouseStockChangedMessage.class);
                    default -> throw new IllegalStateException("Unknown warehouse topic: " + message.getTopic());
                };
                SendResult result = rocketMQTemplate.syncSend(message.getTopic(), payload);
                SendStatus status = result == null ? null : result.getSendStatus();
                failure = status == SendStatus.SEND_OK ? null : "RocketMQ send unconfirmed: " + status;
            } catch (RuntimeException e) {
                log.warn("Publish warehouse outbox failed, id={}", message.getId(), e);
                failure = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            }

            if (failure != null) {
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

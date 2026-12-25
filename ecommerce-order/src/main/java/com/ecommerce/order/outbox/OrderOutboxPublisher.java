package com.ecommerce.order.outbox;

import com.ecommerce.common.dto.AfterSaleRefundRequest;
import com.ecommerce.common.dto.CompensationRefundRequest;
import com.ecommerce.common.dto.CouponReleaseMessage;
import com.ecommerce.common.dto.OrderInventoryMessage;
import com.ecommerce.common.dto.RecommendationSignal;
import com.ecommerce.common.dto.SeckillStockReleaseMessage;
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
public class OrderOutboxPublisher {

    private final OutboxService outboxService;
    private final RocketMQTemplate rocketMQTemplate;
    private final JsonMapper jsonMapper;
    private final int batchSize;

    public OrderOutboxPublisher(OutboxService outboxService, RocketMQTemplate rocketMQTemplate,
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
                Class<?> payloadType = switch (message.getTopic()) {
                    case RecommendationSignal.TOPIC -> RecommendationSignal.class;
                    case AfterSaleRefundRequest.TOPIC -> AfterSaleRefundRequest.class;
                    case CompensationRefundRequest.TOPIC -> CompensationRefundRequest.class;
                    case CouponReleaseMessage.TOPIC -> CouponReleaseMessage.class;
                    case SeckillStockReleaseMessage.TOPIC -> SeckillStockReleaseMessage.class;
                    default -> OrderInventoryMessage.class;
                };
                Object payload = jsonMapper.readValue(message.getPayloadJson(), payloadType);
                SendResult result = rocketMQTemplate.syncSend(message.getTopic(), payload);
                SendStatus status = result == null ? null : result.getSendStatus();
                failure = status == SendStatus.SEND_OK ? null : "RocketMQ send unconfirmed: " + status;
            } catch (RuntimeException e) {
                log.warn("publish order outbox failed, id={}", message.getId(), e);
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

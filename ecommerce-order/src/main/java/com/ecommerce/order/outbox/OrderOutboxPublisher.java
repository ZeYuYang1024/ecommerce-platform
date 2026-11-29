package com.ecommerce.order.outbox;

import com.ecommerce.common.dto.AfterSaleRefundRequest;
import com.ecommerce.common.dto.CompensationRefundRequest;
import com.ecommerce.common.dto.CouponReleaseMessage;
import com.ecommerce.common.dto.OrderInventoryMessage;
import com.ecommerce.common.dto.RecommendationSignal;
import com.ecommerce.common.dto.SeckillStockReleaseMessage;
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
            if (!outboxService.markSending(message)) {
                continue;
            }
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
                rocketMQTemplate.syncSend(message.getTopic(), payload);
                outboxService.markSent(message);
            } catch (RuntimeException e) {
                log.warn("publish order outbox failed, id={}", message.getId(), e);
                outboxService.markFailed(message, e.getMessage());
            }
        }
    }
}

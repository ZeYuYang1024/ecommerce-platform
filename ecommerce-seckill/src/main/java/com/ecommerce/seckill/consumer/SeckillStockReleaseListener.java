package com.ecommerce.seckill.consumer;

import com.ecommerce.common.dto.SeckillStockReleaseMessage;
import com.ecommerce.seckill.service.SeckillService;
import lombok.RequiredArgsConstructor;
import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.apache.rocketmq.spring.core.RocketMQListener;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
@RocketMQMessageListener(topic = SeckillStockReleaseMessage.TOPIC,
        consumerGroup = "${spring.application.name}-stock-release")
public class SeckillStockReleaseListener implements RocketMQListener<SeckillStockReleaseMessage> {
    private final SeckillService seckillService;

    @Override
    public void onMessage(SeckillStockReleaseMessage message) {
        if (message == null || message.getItemId() == null || message.getOrderNo() == null
                || message.getOrderNo().isBlank()) {
            throw new IllegalArgumentException("Invalid seckill stock release message");
        }
        seckillService.releaseOrderStock(message.getItemId(), message.getOrderNo());
    }
}

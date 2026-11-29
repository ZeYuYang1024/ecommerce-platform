package com.ecommerce.order.consumer;

import com.ecommerce.common.dto.SeckillOrderMessage;
import com.ecommerce.order.service.SeckillOrderCreationService;
import lombok.RequiredArgsConstructor;
import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.apache.rocketmq.spring.core.RocketMQListener;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
@RocketMQMessageListener(topic = "seckill-order", consumerGroup = "${spring.application.name}-seckill-order")
public class SeckillOrderConsumer implements RocketMQListener<SeckillOrderMessage> {
    private final SeckillOrderCreationService orderCreationService;

    @Override
    public void onMessage(SeckillOrderMessage message) {
        orderCreationService.create(message);
    }
}

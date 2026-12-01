package com.ecommerce.seckill.consumer;

import com.ecommerce.common.dto.MerchantClosedMessage;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.ecommerce.seckill.entity.SeckillSession;
import com.ecommerce.seckill.mapper.SeckillSessionMapper;
import lombok.RequiredArgsConstructor;
import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.apache.rocketmq.spring.core.RocketMQListener;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
@RocketMQMessageListener(topic = MerchantClosedMessage.TOPIC, consumerGroup = "seckill-merchant-closed")
public class MerchantClosedConsumer implements RocketMQListener<MerchantClosedMessage> {
    private final SeckillSessionMapper sessions;

    @Override
    public void onMessage(MerchantClosedMessage message) {
        sessions.update(null, new LambdaUpdateWrapper<SeckillSession>()
                .eq(SeckillSession::getMerchantId, message.merchantId()).set(SeckillSession::getStatus, 2));
    }
}

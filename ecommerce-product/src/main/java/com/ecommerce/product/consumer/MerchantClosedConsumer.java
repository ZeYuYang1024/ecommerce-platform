package com.ecommerce.product.consumer;

import com.ecommerce.common.dto.MerchantClosedMessage;
import com.ecommerce.product.service.ProductService;
import lombok.RequiredArgsConstructor;
import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.apache.rocketmq.spring.core.RocketMQListener;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
@RocketMQMessageListener(topic = MerchantClosedMessage.TOPIC, consumerGroup = "product-merchant-closed")
public class MerchantClosedConsumer implements RocketMQListener<MerchantClosedMessage> {
    private final ProductService products;

    @Override
    public void onMessage(MerchantClosedMessage message) {
        products.unpublishMerchantProducts(message.merchantId());
    }
}

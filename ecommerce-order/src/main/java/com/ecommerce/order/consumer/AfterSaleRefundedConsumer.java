package com.ecommerce.order.consumer;

import com.ecommerce.common.dto.OrderRefundedMessage;
import com.ecommerce.order.aftersale.OrderAfterSales;
import lombok.RequiredArgsConstructor;
import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.apache.rocketmq.spring.core.RocketMQListener;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
@RocketMQMessageListener(topic = "order-refunded", consumerGroup = "${spring.application.name}-after-sale")
public class AfterSaleRefundedConsumer implements RocketMQListener<OrderRefundedMessage> {
    private final OrderAfterSales.Outcomes outcomes;

    @Override
    public void onMessage(OrderRefundedMessage message) {
        outcomes.finish(message);
    }
}

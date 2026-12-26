package com.ecommerce.order.consumer;

import com.ecommerce.common.dto.OrderPaidMessage;
import com.ecommerce.order.lifecycle.OrderLifecycle;
import lombok.RequiredArgsConstructor;
import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.apache.rocketmq.spring.core.RocketMQListener;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
@RocketMQMessageListener(
    topic = "order-paid",
    consumerGroup = "${spring.application.name}-order-paid"
)
public class OrderPaidConsumer implements RocketMQListener<OrderPaidMessage> {

    private final OrderLifecycle.Events events;

    @Override
    public void onMessage(OrderPaidMessage message) {
        events.onPaymentStatus(message);
    }
}

package com.ecommerce.order.consumer;

import com.ecommerce.common.dto.OrderRefundedMessage;
import com.ecommerce.order.aftersale.OrderAfterSales;
import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.only;
import static org.mockito.Mockito.verify;

class AfterSaleRefundedConsumerTest {
    private final OrderAfterSales.Outcomes outcomes = mock(OrderAfterSales.Outcomes.class);
    private final AfterSaleRefundedConsumer consumer = new AfterSaleRefundedConsumer(outcomes);

    @Test
    void subscribesToRefundResultsInAfterSaleGroup() {
        var listener = AfterSaleRefundedConsumer.class.getAnnotation(RocketMQMessageListener.class);

        assertThat(listener).isNotNull();
        assertThat(listener.topic()).isEqualTo("order-refunded");
        assertThat(listener.consumerGroup()).isEqualTo("${spring.application.name}-after-sale");
    }

    @Test
    void forwardsOriginalMessageOnce() {
        var message = new OrderRefundedMessage();

        consumer.onMessage(message);

        verify(outcomes, only()).finish(same(message));
    }

    @Test
    void propagatesOriginalFailureForBrokerRetry() {
        var message = new OrderRefundedMessage();
        var failure = new IllegalStateException("finish failed");
        doThrow(failure).when(outcomes).finish(same(message));

        assertThatThrownBy(() -> consumer.onMessage(message)).isSameAs(failure);
        verify(outcomes, only()).finish(same(message));
    }
}

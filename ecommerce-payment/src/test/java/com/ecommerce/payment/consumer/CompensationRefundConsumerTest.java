package com.ecommerce.payment.consumer;

import com.ecommerce.common.dto.CompensationRefundRequest;
import com.ecommerce.payment.service.PaymentService;
import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.apache.rocketmq.spring.core.RocketMQListener;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.core.ResolvableType;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;

@ExtendWith(MockitoExtension.class)
class CompensationRefundConsumerTest {
    private static final String NORMAL = """
            {"orderNo":"PAY-EXPIRE","reason":"订单在支付确认前已取消","replay":false}
            """;
    private static final String ADMIN_RETRY = """
            {"orderNo":"PAY-RETRY","reason":"管理员重试订单补偿退款","replay":true}
            """;

    @Mock
    private PaymentService payments;

    @Test
    void shouldSubscribeToRefundRequests() {
        var subscription = CompensationRefundConsumer.class.getAnnotation(RocketMQMessageListener.class);
        assertThat(subscription).isNotNull();
        assertThat(subscription.topic()).isEqualTo("order-refund-required");
        assertThat(subscription.consumerGroup()).isEqualTo("${spring.application.name}-compensation-refund");
    }

    @Test
    void shouldForwardNormalRequestOnce() {
        var request = decode(NORMAL);
        assertThat(request).isEqualTo(new CompensationRefundRequest("PAY-EXPIRE", "订单在支付确认前已取消", false));

        new CompensationRefundConsumer(payments).onMessage(request);

        verify(payments).refundCompensation(same(request));
        verifyNoMoreInteractions(payments);
    }

    @Test
    void shouldForwardAdminRetryOnce() {
        var request = decode(ADMIN_RETRY);
        assertThat(request).isEqualTo(new CompensationRefundRequest("PAY-RETRY", "管理员重试订单补偿退款", true));

        new CompensationRefundConsumer(payments).onMessage(request);

        verify(payments).refundCompensation(same(request));
        verifyNoMoreInteractions(payments);
    }

    @Test
    void shouldPropagateOriginalFailureWithoutRetrying() {
        var request = decode(NORMAL);
        var failure = new IllegalStateException("refund failed");
        doThrow(failure).when(payments).refundCompensation(same(request));
        var consumer = new CompensationRefundConsumer(payments);

        assertThatThrownBy(() -> consumer.onMessage(request)).isSameAs(failure);

        verify(payments).refundCompensation(same(request));
        verifyNoMoreInteractions(payments);
    }

    private CompensationRefundRequest decode(String json) {
        var type = ResolvableType.forClass(CompensationRefundConsumer.class)
                .as(RocketMQListener.class).resolveGeneric(0);
        assertThat(type).isEqualTo(CompensationRefundRequest.class);
        return (CompensationRefundRequest) JsonMapper.builder().build().readValue(json, type);
    }
}

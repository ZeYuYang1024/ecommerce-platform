package com.ecommerce.payment.consumer;

import com.ecommerce.common.dto.AfterSaleRefundRequest;
import com.ecommerce.payment.service.PaymentService;
import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.apache.rocketmq.spring.core.RocketMQListener;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.core.ResolvableType;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;

@ExtendWith(MockitoExtension.class)
class AfterSaleRefundRequestConsumerTest {
    private static final String NORMAL = """
            {"afterSaleId":91,"orderId":101,"orderNo":"O-1","userId":55,
             "reason":"退货","refundAttempt":2,"amount":12.35,"manualRefundKey":null}
            """;
    private static final String MANUAL = """
            {"afterSaleId":null,"orderId":102,"orderNo":"O-2","userId":56,
             "reason":"手工退款","refundAttempt":0,"amount":8.67,"manualRefundKey":"O-2:m-02"}
            """;

    @Mock
    private PaymentService payments;

    @Test
    void shouldSubscribeToAfterSaleRefundRequests() {
        var subscription = AfterSaleRefundRequestConsumer.class.getAnnotation(RocketMQMessageListener.class);
        assertThat(subscription).isNotNull();
        assertThat(subscription.topic()).isEqualTo("after-sale-refund-requested");
        assertThat(subscription.consumerGroup()).isEqualTo("${spring.application.name}-after-sale");
        assertThat(ResolvableType.forClass(AfterSaleRefundRequestConsumer.class)
                .as(RocketMQListener.class).resolveGeneric(0)).isEqualTo(AfterSaleRefundRequest.class);
    }

    @Test
    void shouldForwardAfterSaleRetryOnce() {
        var request = JsonMapper.builder().build().readValue(NORMAL, AfterSaleRefundRequest.class);
        assertThat(request).isEqualTo(new AfterSaleRefundRequest(
                91L, 101L, "O-1", 55L, "退货", 2, new BigDecimal("12.35"), null));
        assertThat(request.manual()).isFalse();
        assertThat(request.outcomeKey()).isEqualTo("91:2");

        new AfterSaleRefundRequestConsumer(payments).onMessage(request);

        verify(payments).refundAfterSale(same(request));
        verifyNoMoreInteractions(payments);
    }

    @Test
    void shouldForwardManualRefundOnce() {
        var request = JsonMapper.builder().build().readValue(MANUAL, AfterSaleRefundRequest.class);
        assertThat(request).isEqualTo(new AfterSaleRefundRequest(
                null, 102L, "O-2", 56L, "手工退款", 0, new BigDecimal("8.67"), "O-2:m-02"));
        assertThat(request.manual()).isTrue();
        assertThat(request.outcomeKey()).isEqualTo("O-2:m-02");

        new AfterSaleRefundRequestConsumer(payments).onMessage(request);

        verify(payments).refundAfterSale(same(request));
        verifyNoMoreInteractions(payments);
    }

    @Test
    void shouldPropagateOriginalFailureWithoutRetrying() {
        var request = JsonMapper.builder().build().readValue(NORMAL, AfterSaleRefundRequest.class);
        var failure = new IllegalStateException("refund failed");
        doThrow(failure).when(payments).refundAfterSale(same(request));
        var consumer = new AfterSaleRefundRequestConsumer(payments);

        assertThatThrownBy(() -> consumer.onMessage(request)).isSameAs(failure);

        verify(payments).refundAfterSale(same(request));
        verifyNoMoreInteractions(payments);
    }
}

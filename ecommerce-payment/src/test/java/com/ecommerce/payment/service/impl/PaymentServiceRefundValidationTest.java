package com.ecommerce.payment.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ecommerce.common.dto.ManualRefundCommand;
import com.ecommerce.common.outbox.OutboxService;
import com.ecommerce.common.result.BusinessException;
import com.ecommerce.common.result.Result;
import com.ecommerce.payment.client.OrderClient;
import com.ecommerce.payment.common.PaymentErrorCode;
import com.ecommerce.payment.dto.request.RefundRequest;
import com.ecommerce.payment.entity.Payment;
import com.ecommerce.payment.entity.Refund;
import com.ecommerce.payment.mapper.PaymentMapper;
import com.ecommerce.payment.mapper.RefundMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PaymentServiceRefundValidationTest {

    @Mock
    private PaymentMapper paymentMapper;

    @Mock
    private RefundMapper refundMapper;

    @Mock
    private OrderClient orderClient;

    @Mock
    private OutboxService outboxService;

    @InjectMocks
    private PaymentServiceImpl service;

    @Test
    void refundShouldRejectAmountGreaterThanPaidAmount() {
        Payment payment = new Payment();
        payment.setId(1L);
        payment.setOrderNo("202605091200000001");
        payment.setAmount(new BigDecimal("6999.00"));
        payment.setStatus(1);

        when(paymentMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(payment);

        RefundRequest request = new RefundRequest();
        request.setReason("over refund");
        request.setAmount(new BigDecimal("7000.00"));

        assertThatThrownBy(() -> service.refund("202605091200000001", request))
                .isInstanceOf(BusinessException.class)
                .extracting(error -> ((BusinessException) error).getErrorCode().getCode())
                .isEqualTo(PaymentErrorCode.REFUND_AMOUNT_INVALID.getCode());

        verify(refundMapper, never()).insert(any(Refund.class));
        verify(paymentMapper, never()).updateById(any(Payment.class));
    }

    @ParameterizedTest(name = "null reply, afterShipment={0}")
    @ValueSource(booleans = {false, true})
    void manualRefundShouldReportUnavailableOnNullReply(boolean afterShipment) {
        assertManualRefundFailure(afterShipment, null, 50010007,
                PaymentErrorCode.REFUND_REQUEST_UNAVAILABLE.getMessage());
    }

    @ParameterizedTest(name = "order rejection, afterShipment={0}")
    @ValueSource(booleans = {false, true})
    void manualRefundShouldPreserveOrderRejection(boolean afterShipment) {
        int code = 40010023;
        String message = "订单已关闭，无法申请退款";
        assertManualRefundFailure(afterShipment, Result.fail(code, message), code, message);
    }

    private void assertManualRefundFailure(boolean afterShipment, Result<Void> reply,
                                           int expectedCode, String expectedMessage) {
        String orderNo = "202605091200000001";
        Payment payment = new Payment();
        payment.setId(1L);
        payment.setOrderNo(orderNo);
        payment.setAmount(new BigDecimal("6999.00"));
        payment.setStatus(1);
        when(paymentMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(payment);

        RefundRequest request = new RefundRequest();
        request.setClientRequestId("manual-refund-1");
        request.setReason("  partial refund  ");
        request.setAmount(new BigDecimal("125.50"));
        var command = new ManualRefundCommand("manual-refund-1", "partial refund", request.getAmount(), afterShipment);
        when(orderClient.requestManualRefund(orderNo, command)).thenReturn(reply);

        BusinessException failure = assertThrows(BusinessException.class, () -> {
            if (afterShipment) {
                service.refundAfterShipment(orderNo, request);
            } else {
                service.refund(orderNo, request);
            }
        });
        assertThat(failure.getErrorCode().getCode()).isEqualTo(expectedCode);
        assertThat(failure.getMessage()).isEqualTo(expectedMessage);

        verify(paymentMapper).selectOne(any(LambdaQueryWrapper.class));
        verify(orderClient).requestManualRefund(orderNo, command);
        verifyNoMoreInteractions(paymentMapper, refundMapper, orderClient, outboxService);
    }
}

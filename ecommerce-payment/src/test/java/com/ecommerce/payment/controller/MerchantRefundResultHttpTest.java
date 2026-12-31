package com.ecommerce.payment.controller;

import com.ecommerce.common.exception.GlobalExceptionHandler;
import com.ecommerce.common.result.BusinessException;
import com.ecommerce.payment.common.PaymentErrorCode;
import com.ecommerce.payment.dto.response.ManualRefundResult;
import com.ecommerce.payment.service.PaymentService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class MerchantRefundResultHttpTest {

    private static final String URL = "/api/v1/admin/merchant/payment/{orderNo}/refund-requests/{requestId}";

    @Mock
    private PaymentService paymentService;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(new MerchantPaymentController(paymentService))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test
    void shouldReturnSuccessfulRefundForMerchant() throws Exception {
        when(paymentService.manualRefundResultByMerchant(2001L, "ORD-1", "REQ-11"))
                .thenReturn(new ManualRefundResult("SUCCESS", "REF-1", null));

        mockMvc.perform(get(URL, "ORD-1", "REQ-11").header("X-Merchant-Id", 2001L))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.status").value("SUCCESS"))
                .andExpect(jsonPath("$.data.refundNo").value("REF-1"))
                .andExpect(jsonPath("$.data.failureReason").value(nullValue()));

        verify(paymentService).manualRefundResultByMerchant(2001L, "ORD-1", "REQ-11");
        verifyNoMoreInteractions(paymentService);
    }

    @Test
    void shouldReturnFailedRefundAsSuccessfulLookup() throws Exception {
        when(paymentService.manualRefundResultByMerchant(2002L, "ORD-2", "REQ-22"))
                .thenReturn(new ManualRefundResult("FAILED", null, "支付状态不支持此次退款"));

        mockMvc.perform(get(URL, "ORD-2", "REQ-22").header("X-Merchant-Id", 2002L))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.status").value("FAILED"))
                .andExpect(jsonPath("$.data.refundNo").value(nullValue()))
                .andExpect(jsonPath("$.data.failureReason").value("支付状态不支持此次退款"));

        verify(paymentService).manualRefundResultByMerchant(2002L, "ORD-2", "REQ-22");
        verifyNoMoreInteractions(paymentService);
    }

    @Test
    void shouldHideRefundFromAnotherMerchant() throws Exception {
        when(paymentService.manualRefundResultByMerchant(2002L, "ORD-1", "REQ-11"))
                .thenThrow(new BusinessException(PaymentErrorCode.PAYMENT_NOT_FOUND));

        mockMvc.perform(get(URL, "ORD-1", "REQ-11").header("X-Merchant-Id", 2002L))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(50010001))
                .andExpect(jsonPath("$.message").value("支付记录不存在"))
                .andExpect(jsonPath("$.data").doesNotHaveJsonPath());

        verify(paymentService).manualRefundResultByMerchant(2002L, "ORD-1", "REQ-11");
        verifyNoMoreInteractions(paymentService);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = "invalid")
    void shouldRejectMissingOrNonNumericMerchantIdBeforeLookup(String merchantId) throws Exception {
        var request = get(URL, "ORD-1", "REQ-11");
        if (merchantId != null) {
            request.header("X-Merchant-Id", merchantId);
        }

        mockMvc.perform(request)
                .andExpect(status().is(greaterThanOrEqualTo(400)));

        verifyNoInteractions(paymentService);
    }
}

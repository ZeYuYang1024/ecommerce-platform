package com.ecommerce.payment.controller;

import com.ecommerce.common.exception.GlobalExceptionHandler;
import com.ecommerce.payment.dto.request.RefundRequest;
import com.ecommerce.payment.service.PaymentService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.only;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class MerchantPaymentControllerValidationTest {

    @Mock
    private PaymentService paymentService;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(new MerchantPaymentController(paymentService))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"0.01", "99999999.99"})
    void refundShouldForwardOmittedOrValidAmount(String amount) throws Exception {
        mockMvc.perform(refundRequest(amount))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));

        ArgumentCaptor<RefundRequest> request = ArgumentCaptor.forClass(RefundRequest.class);
        verify(paymentService, only()).refundByMerchant(eq(2001L), eq("ORD001"), request.capture());
        assertEquals(amount == null ? null : new BigDecimal(amount), request.getValue().getAmount());
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "1.251", "100000000"})
    void refundShouldRejectInvalidAmount(String amount) throws Exception {
        mockMvc.perform(refundRequest(amount))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("amount")));

        verifyNoInteractions(paymentService);
    }

    private MockHttpServletRequestBuilder refundRequest(String amount) {
        String amountField = amount == null ? "" : ", \"amount\": " + amount;
        return post("/api/v1/admin/merchant/payment/ORD001/refund")
                .header("X-Merchant-Id", "2001")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"reason\": \"merchant refund\"" + amountField + "}");
    }
}

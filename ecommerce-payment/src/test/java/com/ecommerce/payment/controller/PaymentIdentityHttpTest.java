package com.ecommerce.payment.controller;

import com.ecommerce.common.exception.GlobalExceptionHandler;
import com.ecommerce.payment.dto.request.PayRequest;
import com.ecommerce.payment.dto.response.PaymentVO;
import com.ecommerce.payment.service.PaymentService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.only;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class PaymentIdentityHttpTest {

    private static final String BASE = "/api/v1/payment";
    private static final String LEGACY = BASE + "/{orderNo}";
    private static final String ORDERS = BASE + "/orders/{orderNo}";
    private static final String ORDER_NO = "202605091200000001";
    private static final long HEADER_USER_ID = 4_294_967_301L;

    @Mock
    private PaymentService paymentService;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(new PaymentController(paymentService))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test
    void payUsesHeaderDespiteConflictingQueryUserId() throws Exception {
        when(paymentService.pay(eq(HEADER_USER_ID), any(PayRequest.class))).thenReturn(payment());

        expectHeaderPayment(payRequest());

        verify(paymentService, only()).pay(eq(HEADER_USER_ID),
                argThat(request -> ORDER_NO.equals(request.getOrderNo())));
    }

    @ParameterizedTest
    @ValueSource(strings = {LEGACY, ORDERS})
    void queryUsesHeaderDespiteConflictingQueryUserId(String path) throws Exception {
        when(paymentService.queryByOrderNoForUser(HEADER_USER_ID, ORDER_NO)).thenReturn(payment());

        expectHeaderPayment(queryRequest(path));

        verify(paymentService, only()).queryByOrderNoForUser(HEADER_USER_ID, ORDER_NO);
    }

    @Test
    void payRejectsQueryUserIdWithoutHeader() throws Exception {
        expectMissingHeader(payRequest());
    }

    @ParameterizedTest
    @ValueSource(strings = {LEGACY, ORDERS})
    void queryRejectsQueryUserIdWithoutHeader(String path) throws Exception {
        expectMissingHeader(queryRequest(path));
    }

    @Test
    void payDoesNotFallBackToQueryUserIdForInvalidHeader() throws Exception {
        expectInvalidHeader(payRequest());
    }

    @ParameterizedTest
    @ValueSource(strings = {LEGACY, ORDERS})
    void queryDoesNotFallBackToQueryUserIdForInvalidHeader(String path) throws Exception {
        expectInvalidHeader(queryRequest(path));
    }

    private MockHttpServletRequestBuilder payRequest() {
        return post(BASE + "/pay").queryParam("userId", "42")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"orderNo":"%s","amount":99.00,"payMethod":"wx_jsapi"}
                        """.formatted(ORDER_NO));
    }

    private MockHttpServletRequestBuilder queryRequest(String path) {
        return get(path, ORDER_NO).queryParam("userId", "42");
    }

    private PaymentVO payment() {
        PaymentVO payment = new PaymentVO();
        payment.setUserId(HEADER_USER_ID);
        payment.setOrderNo(ORDER_NO);
        return payment;
    }

    private void expectHeaderPayment(MockHttpServletRequestBuilder request) throws Exception {
        mockMvc.perform(request.header("X-User-Id", HEADER_USER_ID))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.userId").value(HEADER_USER_ID))
                .andExpect(jsonPath("$.data.orderNo").value(ORDER_NO));
    }

    private void expectMissingHeader(MockHttpServletRequestBuilder request) throws Exception {
        mockMvc.perform(request)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400));

        verifyNoInteractions(paymentService);
    }

    private void expectInvalidHeader(MockHttpServletRequestBuilder request) throws Exception {
        mockMvc.perform(request.header("X-User-Id", "invalid"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value(500));

        verifyNoInteractions(paymentService);
    }
}

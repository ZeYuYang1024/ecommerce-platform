package com.ecommerce.payment.controller;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ecommerce.common.exception.GlobalExceptionHandler;
import com.ecommerce.payment.dto.request.RefundRequest;
import com.ecommerce.payment.dto.response.ManualRefundResult;
import com.ecommerce.payment.dto.response.PaymentVO;
import com.ecommerce.payment.service.PaymentService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.math.BigDecimal;
import java.util.Collections;
import java.util.stream.Stream;

import static org.hamcrest.Matchers.both;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.lessThan;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class MerchantPaymentControllerTest {

    @Mock
    private PaymentService paymentService;

    private MockMvc mockMvc;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(new MerchantPaymentController(paymentService))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test
    void shouldListMerchantPayments() throws Exception {
        PaymentVO payment = new PaymentVO();
        payment.setPaymentNo("PAY001");
        payment.setOrderNo("ORD001");
        payment.setAmount(new BigDecimal("100.00"));

        Page<PaymentVO> page = new Page<>(1, 10, 1);
        page.setRecords(Collections.singletonList(payment));
        when(paymentService.listByMerchant(2001L, null, 1, 10)).thenReturn(page);

        mockMvc.perform(get("/api/v1/admin/merchant/payment")
                        .header("X-Merchant-Id", 2001L))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.records[0].paymentNo").value("PAY001"));

        verify(paymentService).listByMerchant(2001L, null, 1, 10);
    }

    @Test
    void shouldRefundMerchantPayment() throws Exception {
        PaymentVO payment = new PaymentVO();
        payment.setOrderNo("ORD001");
        payment.setStatus(3);

        RefundRequest request = new RefundRequest();
        request.setReason("merchant refund");
        request.setAmount(new BigDecimal("1.00"));
        request.setClientRequestId("REQ123");

        when(paymentService.refundByMerchant(2001L, "ORD001", request)).thenReturn(payment);

        mockMvc.perform(post("/api/v1/admin/merchant/payment/ORD001/refund")
                        .header("X-Merchant-Id", 2001L)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.orderNo").value("ORD001"))
                .andExpect(jsonPath("$.data.status").value(3));

        verify(paymentService).refundByMerchant(2001L, "ORD001", request);
        verifyNoMoreInteractions(paymentService);
    }

    @Test
    void shouldGetMerchantRefundResult() throws Exception {
        ManualRefundResult result = new ManualRefundResult("FAILED", "REF456", "refund declined");
        when(paymentService.manualRefundResultByMerchant(2001L, "ORD001", "REQ123")).thenReturn(result);

        mockMvc.perform(get("/api/v1/admin/merchant/payment/ORD001/refund-requests/REQ123")
                        .header("X-Merchant-Id", 2001L))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.status").value("FAILED"))
                .andExpect(jsonPath("$.data.refundNo").value("REF456"))
                .andExpect(jsonPath("$.data.failureReason").value("refund declined"));

        verify(paymentService).manualRefundResultByMerchant(2001L, "ORD001", "REQ123");
        verifyNoMoreInteractions(paymentService);
    }

    private static Stream<MockHttpServletRequestBuilder> refundRequests() {
        return Stream.of(
                get("/api/v1/admin/merchant/payment/ORD001/refund-requests/REQ123"),
                post("/api/v1/admin/merchant/payment/ORD001/refund")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"reason":"merchant refund","amount":1.00}
                                """));
    }

    @ParameterizedTest
    @MethodSource("refundRequests")
    void shouldRejectMissingMerchantHeader(MockHttpServletRequestBuilder request) throws Exception {
        var response = mockMvc.perform(request)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400))
                .andReturn();

        var error = assertInstanceOf(MissingRequestHeaderException.class, response.getResolvedException());
        assertEquals("X-Merchant-Id", error.getHeaderName());
        verifyNoInteractions(paymentService);
    }

    @ParameterizedTest
    @MethodSource("refundRequests")
    void shouldRejectNonNumericMerchantHeader(MockHttpServletRequestBuilder request) throws Exception {
        var errorCode = both(greaterThanOrEqualTo(400)).and(lessThan(600));
        var response = mockMvc.perform(request.header("X-Merchant-Id", "invalid"))
                .andExpect(status().is(errorCode))
                .andExpect(jsonPath("$.code").value(errorCode))
                .andReturn();

        var error = assertInstanceOf(MethodArgumentTypeMismatchException.class, response.getResolvedException());
        assertEquals("X-Merchant-Id", error.getName());
        assertEquals(Long.class, error.getRequiredType());
        verifyNoInteractions(paymentService);
    }
}

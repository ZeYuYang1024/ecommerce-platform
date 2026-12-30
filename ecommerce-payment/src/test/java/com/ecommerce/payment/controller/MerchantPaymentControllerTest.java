package com.ecommerce.payment.controller;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ecommerce.common.exception.GlobalExceptionHandler;
import com.ecommerce.payment.dto.request.RefundRequest;
import com.ecommerce.payment.dto.response.ManualRefundResult;
import com.ecommerce.payment.dto.response.PaymentVO;
import com.ecommerce.payment.service.PaymentService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.math.BigDecimal;
import java.util.Collections;

import static org.hamcrest.Matchers.both;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.lessThan;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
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

        when(paymentService.refundByMerchant(eq(2001L), eq("ORD001"), any(RefundRequest.class))).thenReturn(payment);

        mockMvc.perform(post("/api/v1/admin/merchant/payment/ORD001/refund")
                        .header("X-Merchant-Id", 2001L)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"merchant refund\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.status").value(3));

        ArgumentCaptor<RefundRequest> request = ArgumentCaptor.forClass(RefundRequest.class);
        verify(paymentService).refundByMerchant(eq(2001L), eq("ORD001"), request.capture());
        verifyNoMoreInteractions(paymentService);
        assertNull(request.getValue().getClientRequestId());
        assertEquals("merchant refund", request.getValue().getReason());
    }

    @Test
    void shouldForwardAllMerchantRefundFields() throws Exception {
        PaymentVO payment = new PaymentVO();
        payment.setOrderNo("ORD002");
        payment.setStatus(3);
        when(paymentService.refundByMerchant(eq(2002L), eq("ORD002"), any(RefundRequest.class)))
                .thenReturn(payment);

        mockMvc.perform(post("/api/v1/admin/merchant/payment/ORD002/refund")
                        .header("X-Merchant-Id", 2002L)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"clientRequestId":"req_42-A","amount":12.34,"reason":"damaged item"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.orderNo").value("ORD002"))
                .andExpect(jsonPath("$.data.status").value(3));

        ArgumentCaptor<RefundRequest> request = ArgumentCaptor.forClass(RefundRequest.class);
        verify(paymentService).refundByMerchant(eq(2002L), eq("ORD002"), request.capture());
        verifyNoMoreInteractions(paymentService);
        assertEquals("req_42-A", request.getValue().getClientRequestId());
        assertEquals(new BigDecimal("12.34"), request.getValue().getAmount());
        assertEquals("damaged item", request.getValue().getReason());
    }

    @Test
    void shouldReturnFailedMerchantRefundResult() throws Exception {
        when(paymentService.manualRefundResultByMerchant(2003L, "ORD003", "req-73"))
                .thenReturn(new ManualRefundResult("FAILED", "RF004", "provider rejected refund"));

        mockMvc.perform(get("/api/v1/admin/merchant/payment/ORD003/refund-requests/req-73")
                        .header("X-Merchant-Id", 2003L))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.status").value("FAILED"))
                .andExpect(jsonPath("$.data.refundNo").value("RF004"))
                .andExpect(jsonPath("$.data.failureReason").value("provider rejected refund"));

        verify(paymentService).manualRefundResultByMerchant(2003L, "ORD003", "req-73");
        verifyNoMoreInteractions(paymentService);
    }

    @Test
    void shouldRejectRefundWithNonNumericMerchantHeader() throws Exception {
        assertNonNumericMerchantRejected(post("/api/v1/admin/merchant/payment/ORD002/refund")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"clientRequestId":"req-42","amount":12.34,"reason":"damaged item"}
                        """));
    }

    @Test
    void shouldRejectRefundResultWithNonNumericMerchantHeader() throws Exception {
        assertNonNumericMerchantRejected(get("/api/v1/admin/merchant/payment/ORD003/refund-requests/req-73"));
    }

    private void assertNonNumericMerchantRejected(MockHttpServletRequestBuilder request) throws Exception {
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

    @Test
    void shouldRejectRefundWithoutMerchantHeader() throws Exception {
        mockMvc.perform(post("/api/v1/admin/merchant/payment/ORD002/refund")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"clientRequestId":"req-42","amount":12.34,"reason":"damaged item"}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400));

        verifyNoInteractions(paymentService);
    }

    @Test
    void shouldRejectRefundResultWithoutMerchantHeader() throws Exception {
        mockMvc.perform(get("/api/v1/admin/merchant/payment/ORD003/refund-requests/req-73"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400));

        verifyNoInteractions(paymentService);
    }

    @Test
    void shouldRejectInvalidClientRequestId() throws Exception {
        mockMvc.perform(post("/api/v1/admin/merchant/payment/ORD002/refund")
                        .header("X-Merchant-Id", 2002L)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"clientRequestId":"bad!","amount":12.34,"reason":"damaged item"}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value(containsString("clientRequestId")));

        verifyNoInteractions(paymentService);
    }
}

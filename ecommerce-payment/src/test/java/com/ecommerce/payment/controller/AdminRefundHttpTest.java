package com.ecommerce.payment.controller;

import com.ecommerce.common.exception.GlobalExceptionHandler;
import com.ecommerce.common.result.BusinessException;
import com.ecommerce.payment.common.PaymentErrorCode;
import com.ecommerce.payment.dto.request.RefundRequest;
import com.ecommerce.payment.dto.response.ManualRefundResult;
import com.ecommerce.payment.dto.response.PaymentVO;
import com.ecommerce.payment.service.PaymentService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.math.BigDecimal;
import java.util.stream.Stream;

import static org.hamcrest.Matchers.startsWith;
import static org.junit.jupiter.api.Assertions.assertEquals;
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
class AdminRefundHttpTest {
    private static final String BASE = "/api/v1/admin/payment/{orderNo}";
    private static final String ORDER = "ORDER-42";
    private static final String REFUND = "/refund";
    private static final String AFTER_SHIPMENT = "/refund-after-shipment";

    @Mock
    private PaymentService paymentService;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(new AdminPaymentController(paymentService))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    private static String body(String reason, String amount, String requestId) {
        return """
                {"reason":"%s","amount":%s,"clientRequestId":"%s"}
                """.formatted(reason, amount, requestId);
    }

    static Stream<Arguments> validRefunds() {
        String longestReason = "r".repeat(256);
        String longestKey = "K_9-".repeat(16);
        return Stream.of(REFUND, AFTER_SHIPMENT).flatMap(path -> Stream.of(
                Arguments.of(path, body("damaged", "0.01", "a"), "damaged", new BigDecimal("0.01"), "a"),
                Arguments.of(path, body(longestReason, "99999999.99", longestKey),
                        longestReason, new BigDecimal("99999999.99"), longestKey),
                Arguments.of(path, "{\"reason\":\"duplicate\"}", "duplicate", null, null)));
    }

    @ParameterizedTest(name = "{index} {0}")
    @MethodSource("validRefunds")
    void shouldDelegateOnlyToMatchingRefundMethod(String path, String json, String reason,
                                                  BigDecimal amount, String requestId) throws Exception {
        PaymentVO payment = new PaymentVO();
        payment.setPaymentNo("PAY-77");
        payment.setOrderNo(ORDER);
        payment.setAmount(new BigDecimal("123.45"));
        payment.setStatus(3);
        if (REFUND.equals(path)) {
            when(paymentService.refund(eq(ORDER), any(RefundRequest.class))).thenReturn(payment);
        } else {
            when(paymentService.refundAfterShipment(eq(ORDER), any(RefundRequest.class))).thenReturn(payment);
        }

        mockMvc.perform(post(BASE + path, ORDER).contentType(MediaType.APPLICATION_JSON).content(json))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.paymentNo").value("PAY-77"))
                .andExpect(jsonPath("$.data.orderNo").value(ORDER))
                .andExpect(jsonPath("$.data.amount").value(123.45))
                .andExpect(jsonPath("$.data.status").value(3));

        var request = ArgumentCaptor.forClass(RefundRequest.class);
        if (REFUND.equals(path)) {
            verify(paymentService).refund(eq(ORDER), request.capture());
        } else {
            verify(paymentService).refundAfterShipment(eq(ORDER), request.capture());
        }
        verifyNoMoreInteractions(paymentService);
        assertEquals(reason, request.getValue().getReason());
        assertEquals(amount, request.getValue().getAmount());
        assertEquals(requestId, request.getValue().getClientRequestId());
    }

    @Test
    void shouldQueryRefundByOrderThenRequestId() throws Exception {
        String requestId = "request_88";
        when(paymentService.manualRefundResult(ORDER, requestId))
                .thenReturn(new ManualRefundResult("FAILED", "RF-23", "declined"));

        mockMvc.perform(get(BASE + "/refund-requests/{requestId}", ORDER, requestId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.status").value("FAILED"))
                .andExpect(jsonPath("$.data.refundNo").value("RF-23"))
                .andExpect(jsonPath("$.data.failureReason").value("declined"));

        verify(paymentService).manualRefundResult(ORDER, requestId);
        verifyNoMoreInteractions(paymentService);
    }

    static Stream<Arguments> invalidRefunds() {
        return Stream.of(REFUND, AFTER_SHIPMENT).flatMap(path -> Stream.of(
                Arguments.of(path, "reason", body("   ", "1.25", "key")),
                Arguments.of(path, "reason", body("r".repeat(257), "1.25", "key")),
                Arguments.of(path, "amount", body("damaged", "0.00", "key")),
                Arguments.of(path, "amount", body("damaged", "100000000", "key")),
                Arguments.of(path, "amount", body("damaged", "1.251", "key")),
                Arguments.of(path, "clientRequestId", body("damaged", "1.25", "")),
                Arguments.of(path, "clientRequestId", body("damaged", "1.25", "bad/key")),
                Arguments.of(path, "clientRequestId", body("damaged", "1.25", "k".repeat(65)))));
    }

    @ParameterizedTest(name = "{index} {0} invalid {1}")
    @MethodSource("invalidRefunds")
    void shouldRejectInvalidFieldBeforeDelegating(String path, String field, String json) throws Exception {
        mockMvc.perform(post(BASE + path, ORDER).contentType(MediaType.APPLICATION_JSON).content(json))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message", startsWith(field + ": ")));

        verifyNoInteractions(paymentService);
    }

    @Test
    void shouldReturnPaymentNotPaidForUnpaidOrderRefund() throws Exception {
        when(paymentService.refund(eq(ORDER), any(RefundRequest.class)))
                .thenThrow(new BusinessException(PaymentErrorCode.PAYMENT_NOT_PAID));

        mockMvc.perform(post(BASE + REFUND, ORDER).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"duplicate\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(50010003))
                .andExpect(jsonPath("$.message").value("订单未支付，无法退款"))
                .andExpect(jsonPath("$.data").doesNotHaveJsonPath());

        var request = ArgumentCaptor.forClass(RefundRequest.class);
        verify(paymentService).refund(eq(ORDER), request.capture());
        verifyNoMoreInteractions(paymentService);
        assertEquals("duplicate", request.getValue().getReason());
        assertNull(request.getValue().getAmount());
        assertNull(request.getValue().getClientRequestId());
    }

    @Test
    void shouldReturnInvalidAmountForExcessiveRefundAfterShipment() throws Exception {
        when(paymentService.refundAfterShipment(eq(ORDER), any(RefundRequest.class)))
                .thenThrow(new BusinessException(PaymentErrorCode.REFUND_AMOUNT_INVALID));

        mockMvc.perform(post(BASE + AFTER_SHIPMENT, ORDER).contentType(MediaType.APPLICATION_JSON)
                        .content(body("damaged", "10.01", "key-42")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(50010005))
                .andExpect(jsonPath("$.message").value("退款金额不合法"))
                .andExpect(jsonPath("$.data").doesNotHaveJsonPath());

        var request = ArgumentCaptor.forClass(RefundRequest.class);
        verify(paymentService).refundAfterShipment(eq(ORDER), request.capture());
        verifyNoMoreInteractions(paymentService);
        assertEquals("damaged", request.getValue().getReason());
        assertEquals(new BigDecimal("10.01"), request.getValue().getAmount());
        assertEquals("key-42", request.getValue().getClientRequestId());
    }
}

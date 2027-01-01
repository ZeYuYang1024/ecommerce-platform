package com.ecommerce.payment.controller;

import com.ecommerce.common.exception.GlobalExceptionHandler;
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
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.MethodArgumentNotValidException;

import java.math.BigDecimal;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.startsWith;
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

    private static final String REFUND = "/api/v1/admin/payment/{orderNo}/refund";
    private static final String AFTER_SHIPMENT = "/api/v1/admin/payment/{orderNo}/refund-after-shipment";

    @Mock
    private PaymentService paymentService;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(new AdminPaymentController(paymentService))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    static Stream<Arguments> refundRequests() {
        return Stream.of(
                Arguments.of("""
                        {"reason":"damaged","amount":12.50,"clientRequestId":"req_1-A"}
                        """, "damaged", new BigDecimal("12.50"), "req_1-A"),
                Arguments.of("""
                        {"reason":"cancelled"}
                        """, "cancelled", null, null));
    }

    @ParameterizedTest
    @MethodSource("refundRequests")
    void refund(String body, String reason, BigDecimal amount, String clientRequestId) throws Exception {
        PaymentVO payment = payment("PAY-1", "ORD-1", 3);
        when(paymentService.refund(eq("ORD-1"), any(RefundRequest.class))).thenReturn(payment);

        assertPaymentResponse(REFUND, "ORD-1", body, payment);

        ArgumentCaptor<RefundRequest> request = ArgumentCaptor.forClass(RefundRequest.class);
        verify(paymentService).refund(eq("ORD-1"), request.capture());
        verifyNoMoreInteractions(paymentService);
        assertRequest(request.getValue(), reason, amount, clientRequestId);
    }

    @ParameterizedTest
    @MethodSource("refundRequests")
    void refundAfterShipment(String body, String reason, BigDecimal amount, String clientRequestId) throws Exception {
        PaymentVO payment = payment("PAY-2", "ORD-2", 4);
        when(paymentService.refundAfterShipment(eq("ORD-2"), any(RefundRequest.class))).thenReturn(payment);

        assertPaymentResponse(AFTER_SHIPMENT, "ORD-2", body, payment);

        ArgumentCaptor<RefundRequest> request = ArgumentCaptor.forClass(RefundRequest.class);
        verify(paymentService).refundAfterShipment(eq("ORD-2"), request.capture());
        verifyNoMoreInteractions(paymentService);
        assertRequest(request.getValue(), reason, amount, clientRequestId);
    }

    private static PaymentVO payment(String paymentNo, String orderNo, int status) {
        PaymentVO payment = new PaymentVO();
        payment.setPaymentNo(paymentNo);
        payment.setOrderNo(orderNo);
        payment.setStatus(status);
        return payment;
    }

    private void assertPaymentResponse(String path, String orderNo, String body, PaymentVO payment) throws Exception {
        mockMvc.perform(post(path, orderNo).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.paymentNo").value(payment.getPaymentNo()))
                .andExpect(jsonPath("$.data.orderNo").value(payment.getOrderNo()))
                .andExpect(jsonPath("$.data.status").value(payment.getStatus()));
    }

    private static void assertRequest(RefundRequest request, String reason, BigDecimal amount, String clientRequestId) {
        assertThat(request.getReason()).isEqualTo(reason);
        assertThat(request.getClientRequestId()).isEqualTo(clientRequestId);
        if (amount == null) {
            assertThat(request.getAmount()).isNull();
        } else {
            assertThat(request.getAmount()).isEqualByComparingTo(amount);
        }
    }

    @Test
    void manualRefundResultUsesOrderAndRequestId() throws Exception {
        when(paymentService.manualRefundResult("ORD-3", "REQ-9"))
                .thenReturn(new ManualRefundResult("FAILED", "RF-7", "provider declined"));

        mockMvc.perform(get("/api/v1/admin/payment/{orderNo}/refund-requests/{requestId}", "ORD-3", "REQ-9"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.status").value("FAILED"))
                .andExpect(jsonPath("$.data.refundNo").value("RF-7"))
                .andExpect(jsonPath("$.data.failureReason").value("provider declined"));

        verify(paymentService).manualRefundResult("ORD-3", "REQ-9");
        verifyNoMoreInteractions(paymentService);
    }

    @ParameterizedTest
    @ValueSource(strings = {REFUND, AFTER_SHIPMENT})
    void rejectsBlankReason(String path) throws Exception {
        assertInvalid(path, """
                {"reason":"   ","amount":12.50,"clientRequestId":"req_1-A"}
                """).andExpect(jsonPath("$.message").value(startsWith("reason:")));
    }

    @ParameterizedTest
    @ValueSource(strings = {REFUND, AFTER_SHIPMENT})
    void rejectsZeroAmount(String path) throws Exception {
        assertInvalid(path, """
                {"reason":"damaged","amount":0,"clientRequestId":"req_1-A"}
                """).andExpect(jsonPath("$.message").value("amount: amount must be greater than 0"));
    }

    @ParameterizedTest
    @ValueSource(strings = {REFUND, AFTER_SHIPMENT})
    void rejectsInvalidClientRequestId(String path) throws Exception {
        assertInvalid(path, """
                {"reason":"damaged","amount":12.50,"clientRequestId":"bad/id"}
                """).andExpect(jsonPath("$.message").value(startsWith("clientRequestId:")));
    }

    private ResultActions assertInvalid(String path, String body) throws Exception {
        var response = mockMvc.perform(post(path, "ORD-1").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(result -> assertThat(result.getResolvedException())
                        .isInstanceOf(MethodArgumentNotValidException.class));
        verifyNoInteractions(paymentService);
        return response;
    }
}

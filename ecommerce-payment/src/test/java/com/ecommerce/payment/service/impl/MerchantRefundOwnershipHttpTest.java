package com.ecommerce.payment.service.impl;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ecommerce.common.exception.GlobalExceptionHandler;
import com.ecommerce.common.outbox.OutboxQuery;
import com.ecommerce.common.outbox.OutboxService;
import com.ecommerce.common.result.Result;
import com.ecommerce.payment.client.OrderClient;
import com.ecommerce.payment.controller.MerchantPaymentController;
import com.ecommerce.payment.mapper.PaymentMapper;
import com.ecommerce.payment.mapper.RefundMapper;
import com.ecommerce.payment.service.RefundLedger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.PlatformTransactionManager;

import java.util.stream.Stream;

import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.lessThan;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class MerchantRefundOwnershipHttpTest {
    @Mock private PaymentMapper paymentMapper;
    @Mock private RefundMapper refundMapper;
    @Mock private OrderClient orderClient;
    @Mock private OutboxService outboxService;
    @Mock private RefundLedger ledger;
    @Mock private PlatformTransactionManager transactionManager;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        var service = new PaymentServiceImpl(paymentMapper, refundMapper, orderClient, outboxService);
        service.configure(ledger, transactionManager);
        mockMvc = MockMvcBuilders.standaloneSetup(new MerchantPaymentController(service))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    private static MockHttpServletRequestBuilder refundRequest() {
        return post("/api/v1/admin/merchant/payment/ORD002/refund")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"clientRequestId":"req-42","amount":12.34,"reason":"damaged"}
                        """);
    }

    static Stream<Arguments> deniedOwnership() {
        Result<Boolean> unavailable = Result.ok(true);
        unavailable.setCode(503);
        return Stream.of(
                Arguments.of("not owner", Result.ok(false)),
                Arguments.of("missing response", null),
                Arguments.of("failure with true data", unavailable),
                Arguments.of("missing data", Result.<Boolean>ok()));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("deniedOwnership")
    void hidesPaymentWhenOwnershipIsUnconfirmed(String scenario, Result<Boolean> ownership) throws Exception {
        when(orderClient.merchantOwnsEntireOrder(2002L, "ORD002")).thenReturn(ownership);

        mockMvc.perform(refundRequest().header("X-Merchant-Id", "2002"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(50010001))
                .andExpect(jsonPath("$.message").value("支付记录不存在"))
                .andExpect(jsonPath("$.data").doesNotHaveJsonPath());

        verify(orderClient).merchantOwnsEntireOrder(2002L, "ORD002");
        verifyNoMoreInteractions(orderClient);
        verifyNoRefundProcessing();
    }

    @Test
    void rejectsMissingMerchantHeaderBeforeOwnershipLookup() throws Exception {
        mockMvc.perform(refundRequest())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400));

        verifyNoInteractions(orderClient);
        verifyNoRefundProcessing();
    }

    @Test
    void rejectsNonNumericMerchantHeaderBeforeOwnershipLookup() throws Exception {
        mockMvc.perform(refundRequest().header("X-Merchant-Id", "invalid"))
                .andExpect(status().is(allOf(greaterThanOrEqualTo(400), lessThan(600))));

        verifyNoInteractions(orderClient);
        verifyNoRefundProcessing();
    }

    private static MockHttpServletRequestBuilder refundResultRequest() {
        return get("/api/v1/admin/merchant/payment/{orderNo}/refund-requests/{requestId}", "ORD002", "req-42")
                .header("X-Merchant-Id", "2002");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("deniedOwnership")
    void hidesRefundResultWhenOwnershipIsUnconfirmed(String scenario, Result<Boolean> ownership) throws Exception {
        when(orderClient.merchantOwnsEntireOrder(2002L, "ORD002")).thenReturn(ownership);

        mockMvc.perform(refundResultRequest())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(50010001))
                .andExpect(jsonPath("$.message").value("支付记录不存在"))
                .andExpect(jsonPath("$.data").doesNotHaveJsonPath());

        verify(orderClient).merchantOwnsEntireOrder(2002L, "ORD002");
        verifyNoMoreInteractions(orderClient);
        verifyNoRefundProcessing();
    }

    @Test
    void checksOwnershipBeforeReadingOutboxAndFallingBackToOrderState() throws Exception {
        var query = new OutboxQuery("manual-refund", "order-refunded", null, "ORD002:req-42");
        when(orderClient.merchantOwnsEntireOrder(2002L, "ORD002")).thenReturn(Result.ok(true));
        when(outboxService.queryMessages(query, 1, 1)).thenReturn(new Page<>());
        when(orderClient.manualRefundState("ORD002", "req-42")).thenReturn(Result.ok("PENDING"));

        mockMvc.perform(refundResultRequest())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.status").value("PENDING"));

        var calls = inOrder(orderClient, outboxService);
        calls.verify(orderClient).merchantOwnsEntireOrder(2002L, "ORD002");
        calls.verify(outboxService).queryMessages(query, 1, 1);
        calls.verify(orderClient).manualRefundState("ORD002", "req-42");
        verifyNoMoreInteractions(orderClient, outboxService);
        verifyNoInteractions(paymentMapper, refundMapper, ledger, transactionManager);
    }

    private void verifyNoRefundProcessing() {
        verifyNoInteractions(paymentMapper, refundMapper, ledger, transactionManager, outboxService);
    }
}

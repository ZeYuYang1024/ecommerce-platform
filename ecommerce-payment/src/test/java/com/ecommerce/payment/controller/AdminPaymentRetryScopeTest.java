package com.ecommerce.payment.controller;

import com.ecommerce.common.exception.GlobalExceptionHandler;
import com.ecommerce.common.outbox.OutboxQuery;
import com.ecommerce.payment.service.PaymentService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class AdminPaymentRetryScopeTest {

    private static final String URL = "/api/v1/admin/payment/outbox/retry-batch";

    @Mock
    private PaymentService paymentService;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(new AdminPaymentController(paymentService))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test
    void retriesByTopicAlone() throws Exception {
        assertRetry("""
                {"topic":"order-paid","limit":7}
                """, "order-paid", null, null, 7);
    }

    @Test
    void retriesByStatusAlone() throws Exception {
        assertRetry("""
                {"status":0,"limit":11}
                """, null, 0, null, 11);
    }

    @Test
    void retriesByAggregateIdAlone() throws Exception {
        assertRetry("""
                {"aggregateId":"pay-42","limit":13}
                """, null, null, "pay-42", 13);
    }

    @Test
    void preservesAllFiltersTogether() throws Exception {
        assertRetry("""
                {"topic":"payment-refunded","status":3,"aggregateId":"pay-95","limit":17}
                """, "payment-refunded", 3, "pay-95", 17);
    }

    private void assertRetry(String body, String topic, Integer expectedStatus, String aggregateId, int limit)
            throws Exception {
        when(paymentService.retryOutboxBatch(any(OutboxQuery.class), eq(limit))).thenReturn(2);

        mockMvc.perform(post(URL).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data").value(2));

        var captor = ArgumentCaptor.forClass(OutboxQuery.class);
        verify(paymentService).retryOutboxBatch(captor.capture(), eq(limit));
        verifyNoMoreInteractions(paymentService);
        OutboxQuery query = captor.getValue();
        assertEquals("payment", query.getAggregateType());
        assertEquals(topic, query.getTopic());
        assertEquals(expectedStatus, query.getStatus());
        assertEquals(aggregateId, query.getAggregateId());
    }

    @Test
    void rejectsWhitespaceOnlyFilters() throws Exception {
        mockMvc.perform(post(URL).contentType(MediaType.APPLICATION_JSON).content("""
                        {"topic":"   ","aggregateId":" \\t ","limit":19}
                        """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("retry batch requires a filter"));

        verifyNoInteractions(paymentService);
    }
}

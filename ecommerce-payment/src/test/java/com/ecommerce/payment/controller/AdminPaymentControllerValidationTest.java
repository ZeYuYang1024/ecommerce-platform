package com.ecommerce.payment.controller;

import com.ecommerce.common.exception.GlobalExceptionHandler;
import com.ecommerce.common.outbox.OutboxMapper;
import com.ecommerce.common.outbox.OutboxPersistenceException;
import com.ecommerce.common.outbox.OutboxServiceImpl;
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
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class AdminPaymentControllerValidationTest {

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
    void retryOutboxShouldRejectMissingMessageId() throws Exception {
        mockMvc.perform(post("/api/v1/admin/payment/outbox/retry")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("messageId is required"));

        verifyNoInteractions(paymentService);
    }

    @Test
    void retryOutboxBatchShouldRejectMissingLimit() throws Exception {
        mockMvc.perform(post("/api/v1/admin/payment/outbox/retry-batch")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "topic": "order-paid"
                                }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("limit is required"));

        verifyNoInteractions(paymentService);
    }

    @Test
    void retryOutboxBatchShouldRejectMissingFilter() throws Exception {
        mockMvc.perform(post("/api/v1/admin/payment/outbox/retry-batch")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "limit": 20
                                }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("retry batch requires a filter"));

        verifyNoInteractions(paymentService);
    }

    @ParameterizedTest
    @ValueSource(ints = {2, 99})
    void retryBatchShouldReturnBadRequestForRejectedStatus(int requestedStatus) throws Exception {
        OutboxMapper mapper = mock(OutboxMapper.class);
        var outboxService = new OutboxServiceImpl(mapper, null);
        when(paymentService.retryOutboxBatch(any(), anyInt())).thenAnswer(call ->
                outboxService.retryBatch(call.getArgument(0), call.getArgument(1)));

        mockMvc.perform(post("/api/v1/admin/payment/outbox/retry-batch")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"status": %d, "limit": 20}
                                """.formatted(requestedStatus)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("retry batch supports only PENDING, FAILED or expired SENDING"));

        verifyNoInteractions(mapper);
    }

    @Test
    void retryBatchShouldRejectZeroLimitBeforeCallingTheService() throws Exception {
        mockMvc.perform(post("/api/v1/admin/payment/outbox/retry-batch")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"topic":"order-paid", "limit":0}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400));

        verifyNoInteractions(paymentService);
    }

    @Test
    void retryBatchShouldRejectLimitAboveMaximum() throws Exception {
        OutboxMapper mapper = mock(OutboxMapper.class);
        var outboxService = new OutboxServiceImpl(mapper, null);
        when(paymentService.retryOutboxBatch(any(), anyInt())).thenAnswer(call ->
                outboxService.retryBatch(call.getArgument(0), call.getArgument(1)));

        mockMvc.perform(post("/api/v1/admin/payment/outbox/retry-batch")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"topic":"order-paid", "limit":101}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("retry batch limit must be between 1 and 100"));

        verifyNoInteractions(mapper);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 3})
    void retryBatchShouldReturnTheAffectedCount(int affected) throws Exception {
        when(paymentService.retryOutboxBatch(any(), anyInt())).thenReturn(affected);

        mockMvc.perform(post("/api/v1/admin/payment/outbox/retry-batch")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"topic":"order-paid", "limit":20}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data").value(affected));
    }

    @Test
    void retryBatchShouldHidePersistenceDetails() throws Exception {
        when(paymentService.retryOutboxBatch(any(), anyInt()))
                .thenThrow(new OutboxPersistenceException("retryBatch", new IllegalStateException("SQL detail")));

        mockMvc.perform(post("/api/v1/admin/payment/outbox/retry-batch")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"topic":"order-paid", "limit":20}
                                """))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value(500))
                .andExpect(jsonPath("$.message").value("Internal server error"));
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1})
    void retryMessageShouldKeepTheExistingCountContract(int affected) throws Exception {
        when(paymentService.retryOutboxMessage(42L)).thenReturn(affected);

        mockMvc.perform(post("/api/v1/admin/payment/outbox/retry")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"messageId":42}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data").value(affected));
    }
}

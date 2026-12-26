package com.ecommerce.order.controller;

import com.ecommerce.common.exception.GlobalExceptionHandler;
import com.ecommerce.common.outbox.OutboxMapper;
import com.ecommerce.common.outbox.OutboxPersistenceException;
import com.ecommerce.common.outbox.OutboxServiceImpl;
import com.ecommerce.order.internalapi.OrderInternalApi;
import com.ecommerce.order.query.OrderQueries;
import com.ecommerce.order.lifecycle.OrderLifecycle;
import com.ecommerce.order.outboxoperations.OrderOutboxOperations;
import com.ecommerce.order.outboxoperations.OrderOutboxOperationsFixture;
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

import static org.mockito.Mockito.verify;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class AdminOrderControllerValidationTest {

    @Mock
    private OrderOutboxOperations outboxOperations;

    @Mock
    private OrderLifecycle lifecycle;

    @Mock
    private OrderQueries.Management queries;

    @Mock
    private OrderInternalApi internalApi;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(new AdminOrderController(outboxOperations, lifecycle, queries, internalApi))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test
    void updateStatusShouldRejectMissingStatus() throws Exception {
        mockMvc.perform(put("/api/v1/admin/orders/1/status")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("status")));

        verifyNoInteractions(outboxOperations, lifecycle);
    }

    @Test
    void updateStatusShouldRejectOutOfRangeStatus() throws Exception {
        mockMvc.perform(put("/api/v1/admin/orders/1/status")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "status": 99
                                }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("status")));

        verifyNoInteractions(outboxOperations, lifecycle);
    }

    @Test
    void updateStatusShouldRejectLegacyRefundedStatus() throws Exception {
        mockMvc.perform(put("/api/v1/admin/orders/1/status")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "status": 5
                                }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("status")));

        verifyNoInteractions(outboxOperations, lifecycle);
    }

    @Test
    void updateStatusShouldRejectManualShippedStatus() throws Exception {
        mockMvc.perform(put("/api/v1/admin/orders/1/status")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "status": 2
                                }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("status")));

        verifyNoInteractions(outboxOperations, lifecycle);
    }

    @Test
    void updateStatusShouldRejectManualCompletedStatus() throws Exception {
        mockMvc.perform(put("/api/v1/admin/orders/1/status")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "status": 3
                                }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("status")));

        verifyNoInteractions(outboxOperations, lifecycle);
    }

    @Test
    void updateStatusShouldRejectMerchantWithoutMerchantHeader() throws Exception {
        mockMvc.perform(put("/api/v1/admin/orders/1/status")
                        .header("X-User-Type", "merchant")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "status": 1
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(40010007));

        verifyNoInteractions(outboxOperations, lifecycle);
    }

    @Test
    void orderShipEndpointShouldNotExist() throws Exception {
        mockMvc.perform(put("/api/v1/admin/orders/1/ship"))
                .andExpect(status().isNotFound());

        verifyNoInteractions(outboxOperations, lifecycle);
    }

    @Test
    void retryOutboxShouldRejectMissingMessageId() throws Exception {
        mockMvc.perform(post("/api/v1/admin/orders/outbox/retry")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("messageId is required"));

        verifyNoInteractions(outboxOperations);
    }

    @Test
    void retryOutboxBatchShouldRejectMissingLimit() throws Exception {
        mockMvc.perform(post("/api/v1/admin/orders/outbox/retry-batch")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "topic": "order-created"
                                }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("limit is required"));

        verifyNoInteractions(outboxOperations);
    }

    @Test
    void retryOutboxBatchShouldRejectMissingFilter() throws Exception {
        mockMvc.perform(post("/api/v1/admin/orders/outbox/retry-batch")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "limit": 20
                                }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("retry batch requires a filter"));

        verifyNoInteractions(outboxOperations);
    }

    @ParameterizedTest
    @ValueSource(ints = {2, 99})
    void retryBatchShouldReturnBadRequestForRejectedStatus(int requestedStatus) throws Exception {
        OutboxMapper mapper = mock(OutboxMapper.class);
        var operations = OrderOutboxOperationsFixture.create(new OutboxServiceImpl(mapper, null));
        when(outboxOperations.retryBatch(any(), anyInt())).thenAnswer(call ->
                operations.retryBatch(call.getArgument(0), call.getArgument(1)));

        mockMvc.perform(post("/api/v1/admin/orders/outbox/retry-batch")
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
        mockMvc.perform(post("/api/v1/admin/orders/outbox/retry-batch")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"topic":"order-created", "limit":0}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400));

        verifyNoInteractions(outboxOperations);
    }

    @Test
    void retryBatchShouldRejectLimitAboveMaximum() throws Exception {
        OutboxMapper mapper = mock(OutboxMapper.class);
        var operations = OrderOutboxOperationsFixture.create(new OutboxServiceImpl(mapper, null));
        when(outboxOperations.retryBatch(any(), anyInt())).thenAnswer(call ->
                operations.retryBatch(call.getArgument(0), call.getArgument(1)));

        mockMvc.perform(post("/api/v1/admin/orders/outbox/retry-batch")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"topic":"order-created", "limit":101}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("retry batch limit must be between 1 and 100"));

        verifyNoInteractions(mapper);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 3})
    void retryBatchShouldReturnTheAffectedCount(int affected) throws Exception {
        when(outboxOperations.retryBatch(any(), anyInt())).thenReturn(affected);

        mockMvc.perform(post("/api/v1/admin/orders/outbox/retry-batch")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"topic":"order-created", "limit":20}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data").value(affected));
    }

    @Test
    void retryBatchShouldHidePersistenceDetails() throws Exception {
        when(outboxOperations.retryBatch(any(), anyInt()))
                .thenThrow(new OutboxPersistenceException("retryBatch", new IllegalStateException("SQL detail")));

        mockMvc.perform(post("/api/v1/admin/orders/outbox/retry-batch")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"topic":"order-created", "limit":20}
                                """))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value(500))
                .andExpect(jsonPath("$.message").value("Internal server error"));
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1})
    void retryMessageShouldKeepTheExistingCountContract(int affected) throws Exception {
        when(outboxOperations.retryOne(42L)).thenReturn(affected);

        mockMvc.perform(post("/api/v1/admin/orders/outbox/retry")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"messageId":42}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data").value(affected));
    }
}

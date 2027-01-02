package com.ecommerce.payment.controller;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.ecommerce.common.exception.GlobalExceptionHandler;
import com.ecommerce.common.outbox.OutboxMapper;
import com.ecommerce.common.outbox.OutboxMessage;
import com.ecommerce.common.outbox.OutboxPayloadSerializer;
import com.ecommerce.common.outbox.OutboxPersistenceException;
import com.ecommerce.common.outbox.OutboxServiceImpl;
import com.ecommerce.payment.client.OrderClient;
import com.ecommerce.payment.mapper.PaymentMapper;
import com.ecommerce.payment.mapper.RefundMapper;
import com.ecommerce.payment.service.impl.PaymentServiceImpl;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.apache.ibatis.exceptions.PersistenceException;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.ArgumentMatchers.notNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class AdminPaymentSingleRetryTest {

    private static final String SENSITIVE_MARKER = "private-outbox-db-detail";

    private final OutboxMapper outboxMapper = mock(OutboxMapper.class);
    private MockMvc mockMvc;

    @BeforeAll
    static void initMybatisMetadata() {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "payment-retry-test");
        assistant.setCurrentNamespace(OutboxMapper.class.getName());
        TableInfoHelper.initTableInfo(assistant, OutboxMessage.class);
    }

    @BeforeEach
    void setUp() {
        var outboxService = new OutboxServiceImpl(outboxMapper, mock(OutboxPayloadSerializer.class));
        var paymentService = new PaymentServiceImpl(mock(PaymentMapper.class), mock(RefundMapper.class),
                mock(OrderClient.class), outboxService);
        mockMvc = MockMvcBuilders.standaloneSetup(new AdminPaymentController(paymentService))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1})
    void retryShouldReturnUpdatedCount(int updated) throws Exception {
        when(outboxMapper.update(isNull(), notNull())).thenReturn(updated);

        retryMessage().andExpect(status().isOk())
                .andExpect(jsonPath("$.data").value(updated));
    }

    @Test
    void retryShouldWrapSpringWriteFailure() throws Exception {
        assertWriteFailure(new DataAccessResourceFailureException(SENSITIVE_MARKER));
    }

    @Test
    void retryShouldWrapMybatisWriteFailure() throws Exception {
        assertWriteFailure(new PersistenceException(SENSITIVE_MARKER));
    }

    private void assertWriteFailure(RuntimeException cause) throws Exception {
        when(outboxMapper.update(isNull(), notNull())).thenThrow(cause);

        var result = retryMessage().andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value(500))
                .andExpect(jsonPath("$.message").value("Internal server error"))
                .andReturn();

        assertThat(result.getResolvedException()).isInstanceOfSatisfying(OutboxPersistenceException.class, failure -> {
            assertThat(failure.getOperation()).isEqualTo("retryMessage");
            assertThat(failure.getCause()).isSameAs(cause);
        });
        assertThat(result.getResponse().getContentAsString()).doesNotContain(SENSITIVE_MARKER);
    }

    private ResultActions retryMessage() throws Exception {
        var response = mockMvc.perform(post("/api/v1/admin/payment/outbox/retry")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"messageId\":42}"));
        verify(outboxMapper).update(isNull(), notNull());
        return response;
    }
}

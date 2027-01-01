package com.ecommerce.payment.controller;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ecommerce.common.outbox.OutboxQuery;
import com.ecommerce.common.outbox.OutboxSummary;
import com.ecommerce.payment.dto.response.OutboxMessageVO;
import com.ecommerce.payment.service.PaymentService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class AdminPaymentOutboxReadTest {

    private final PaymentService paymentService = mock(PaymentService.class);
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new AdminPaymentController(paymentService)).build();
    private final ArgumentCaptor<OutboxQuery> query = ArgumentCaptor.forClass(OutboxQuery.class);

    @Test
    void listShouldPassAllFiltersAndRequestedPagination() throws Exception {
        when(paymentService.listOutbox(any(), eq(2), eq(25))).thenReturn(messagePage(2, 25));

        mvc.perform(get("/api/v1/admin/payment/outbox")
                        .param("topic", "order-paid")
                        .param("status", "3")
                        .param("aggregateId", "ORD-9")
                        .param("page", "2")
                        .param("size", "25"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.records[0].aggregateId").value("ORD-9"));

        verify(paymentService).listOutbox(query.capture(), eq(2), eq(25));
        assertFilteredQuery(query.getValue());
        verifyNoMoreInteractions(paymentService);
    }

    @Test
    void listWithoutParametersShouldUseDefaultPaginationAndNoFilters() throws Exception {
        when(paymentService.listOutbox(any(), eq(1), eq(10))).thenReturn(messagePage(1, 10));

        mvc.perform(get("/api/v1/admin/payment/outbox"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.records[0].aggregateId").value("ORD-9"));

        verify(paymentService).listOutbox(query.capture(), eq(1), eq(10));
        assertUnfilteredQuery(query.getValue());
        verifyNoMoreInteractions(paymentService);
    }

    @Test
    void summaryShouldPassAllFilters() throws Exception {
        when(paymentService.getOutboxSummary(any())).thenReturn(new OutboxSummary(1, 0, 2, 7));

        mvc.perform(get("/api/v1/admin/payment/outbox/summary")
                        .param("topic", "order-paid")
                        .param("status", "3")
                        .param("aggregateId", "ORD-9"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.failedCount").value(7));

        verify(paymentService).getOutboxSummary(query.capture());
        assertFilteredQuery(query.getValue());
        verifyNoMoreInteractions(paymentService);
    }

    @Test
    void summaryWithoutParametersShouldUseNoFilters() throws Exception {
        when(paymentService.getOutboxSummary(any())).thenReturn(new OutboxSummary(4, 2, 6, 11));

        mvc.perform(get("/api/v1/admin/payment/outbox/summary"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.failedCount").value(11));

        verify(paymentService).getOutboxSummary(query.capture());
        assertUnfilteredQuery(query.getValue());
        verifyNoMoreInteractions(paymentService);
    }

    private static Page<OutboxMessageVO> messagePage(int page, int size) {
        OutboxMessageVO message = new OutboxMessageVO();
        message.setAggregateId("ORD-9");
        Page<OutboxMessageVO> result = new Page<>(page, size, (page - 1L) * size + 1);
        result.setRecords(List.of(message));
        return result;
    }

    private static void assertFilteredQuery(OutboxQuery query) {
        assertThat(query.getAggregateType()).isEqualTo("payment");
        assertThat(query.getTopic()).isEqualTo("order-paid");
        assertThat(query.getStatus()).isEqualTo(3);
        assertThat(query.getAggregateId()).isEqualTo("ORD-9");
    }

    private static void assertUnfilteredQuery(OutboxQuery query) {
        assertThat(query.getAggregateType()).isEqualTo("payment");
        assertThat(query.getTopic()).isNull();
        assertThat(query.getStatus()).isNull();
        assertThat(query.getAggregateId()).isNull();
    }
}

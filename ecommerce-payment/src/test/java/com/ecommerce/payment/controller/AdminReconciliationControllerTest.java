package com.ecommerce.payment.controller;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ecommerce.common.config.JacksonConfig;
import com.ecommerce.payment.dto.response.ReconciliationVO;
import com.ecommerce.payment.service.ReconciliationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.util.List;

import static org.hamcrest.Matchers.is;
import static org.mockito.Mockito.only;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class AdminReconciliationControllerTest {

    private static final String BASE = "/api/v1/admin/reconciliation";

    @Mock
    private ReconciliationService reconciliationService;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        try (var context = new AnnotationConfigApplicationContext(JacksonConfig.class)) {
            var mapper = context.getBean(JsonMapper.class);
            mockMvc = MockMvcBuilders.standaloneSetup(new AdminReconciliationController(reconciliationService))
                    .setMessageConverters(new JacksonJsonHttpMessageConverter(mapper))
                    .build();
        }
    }

    @Test
    void shouldRunReconciliationAndReturnBatch() throws Exception {
        when(reconciliationService.runReconciliation()).thenReturn(batch(12L, "REC012"));

        mockMvc.perform(post(BASE + "/run"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.batchNo").value("REC012"));

        verify(reconciliationService, only()).runReconciliation();
    }

    @Test
    void shouldListBatchesWithDefaultPagination() throws Exception {
        Page<ReconciliationVO> page = new Page<>(1, 10, 1);
        page.setRecords(List.of(batch(1L, "REC001")));
        when(reconciliationService.listReconciliations(1, 10)).thenReturn(page);

        mockMvc.perform(get(BASE))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.current", is("1")))
                .andExpect(jsonPath("$.data.size", is("10")))
                .andExpect(jsonPath("$.data.total", is("1")))
                .andExpect(jsonPath("$.data.records[0].id", is("1")))
                .andExpect(jsonPath("$.data.records[0].batchNo").value("REC001"));

        verify(reconciliationService, only()).listReconciliations(1, 10);
    }

    @Test
    void shouldListBatchesWithExplicitPagination() throws Exception {
        Page<ReconciliationVO> page = new Page<>(2, 7, 8);
        page.setRecords(List.of(batch(8L, "REC008")));
        when(reconciliationService.listReconciliations(2, 7)).thenReturn(page);

        mockMvc.perform(get(BASE).param("page", "2").param("size", "7"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.current", is("2")))
                .andExpect(jsonPath("$.data.size", is("7")))
                .andExpect(jsonPath("$.data.total", is("8")))
                .andExpect(jsonPath("$.data.records[0].id", is("8")))
                .andExpect(jsonPath("$.data.records[0].batchNo").value("REC008"));

        verify(reconciliationService, only()).listReconciliations(2, 7);
    }

    @Test
    void shouldPreserveLargeIdsAndReturnDifferenceDetails() throws Exception {
        long id = 9007199254740993L;
        ReconciliationVO batch = batch(id, "REC009");
        var detail = new ReconciliationVO.DetailVO();
        detail.setId(9007199254740995L);
        detail.setDiffReason("Amount mismatch");
        detail.setAmount(new BigDecimal("42.75"));
        batch.setDetails(List.of(detail));
        when(reconciliationService.getReconciliationDetail(id)).thenReturn(batch);

        mockMvc.perform(get(BASE + "/{id}", id))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.id", is("9007199254740993")))
                .andExpect(jsonPath("$.data.batchNo").value("REC009"))
                .andExpect(jsonPath("$.data.details[0].id", is("9007199254740995")))
                .andExpect(jsonPath("$.data.details[0].diffReason").value("Amount mismatch"))
                .andExpect(jsonPath("$.data.details[0].amount").isNumber())
                .andExpect(jsonPath("$.data.details[0].amount").value(42.75));

        verify(reconciliationService, only()).getReconciliationDetail(id);
    }

    @Test
    void shouldOmitDataWhenBatchIsMissing() throws Exception {
        when(reconciliationService.getReconciliationDetail(99L)).thenReturn(null);

        mockMvc.perform(get(BASE + "/{id}", 99L))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.message").value("success"))
                .andExpect(jsonPath("$.data").doesNotHaveJsonPath());

        verify(reconciliationService, only()).getReconciliationDetail(99L);
    }

    private static ReconciliationVO batch(long id, String batchNo) {
        var batch = new ReconciliationVO();
        batch.setId(id);
        batch.setBatchNo(batchNo);
        return batch;
    }
}

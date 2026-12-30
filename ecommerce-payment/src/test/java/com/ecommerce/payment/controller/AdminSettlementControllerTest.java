package com.ecommerce.payment.controller;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ecommerce.common.exception.GlobalExceptionHandler;
import com.ecommerce.common.result.BusinessException;
import com.ecommerce.payment.common.PaymentErrorCode;
import com.ecommerce.payment.dto.response.SettlementVO;
import com.ecommerce.payment.service.SettlementService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.math.BigDecimal;
import java.util.List;

import static org.mockito.Mockito.only;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class AdminSettlementControllerTest {

    private static final String URL = "/api/v1/admin/settlements";

    @Mock
    private SettlementService settlementService;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(new AdminSettlementController(settlementService))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test
    void shouldPassNullWhenDateIsOmitted() throws Exception {
        assertGeneration(post(URL), null);
    }

    @Test
    void shouldForwardHistoricalDateUnchanged() throws Exception {
        assertGeneration(post(URL).param("date", "2024-02-29"), "2024-02-29");
    }

    private void assertGeneration(MockHttpServletRequestBuilder request, String date) throws Exception {
        when(settlementService.generateSettlement(date)).thenReturn(settlement());

        mockMvc.perform(request)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.netAmount").value(123.45));

        verify(settlementService, only()).generateSettlement(date);
    }

    @Test
    void shouldMapInvalidDateBusinessException() throws Exception {
        when(settlementService.generateSettlement("2024-02-30"))
                .thenThrow(new BusinessException(PaymentErrorCode.SETTLEMENT_DATE_INVALID));

        mockMvc.perform(post(URL).param("date", "2024-02-30"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(50010008));

        verify(settlementService, only()).generateSettlement("2024-02-30");
    }

    @Test
    void shouldUseDefaultPagination() throws Exception {
        assertList(get(URL), 1, 10);
    }

    @Test
    void shouldForwardExplicitPageAndSizeInOrder() throws Exception {
        assertList(get(URL).param("page", "3").param("size", "7"), 3, 7);
    }

    private void assertList(MockHttpServletRequestBuilder request, int page, int size) throws Exception {
        Page<SettlementVO> result = new Page<>(page, size, 15);
        result.setRecords(List.of(settlement()));
        when(settlementService.listSettlements(page, size)).thenReturn(result);

        mockMvc.perform(request)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.current").value(page))
                .andExpect(jsonPath("$.data.size").value(size))
                .andExpect(jsonPath("$.data.total").value(15))
                .andExpect(jsonPath("$.data.records[0].netAmount").value(123.45));

        verify(settlementService, only()).listSettlements(page, size);
    }

    @ParameterizedTest
    @ValueSource(strings = {"page", "size"})
    void shouldPreserveCurrent500MappingForNonNumericPagination(String parameter) throws Exception {
        mockMvc.perform(get(URL).param(parameter, "abc"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value(500));

        verifyNoInteractions(settlementService);
    }

    private SettlementVO settlement() {
        SettlementVO settlement = new SettlementVO();
        settlement.setNetAmount(new BigDecimal("123.45"));
        return settlement;
    }
}

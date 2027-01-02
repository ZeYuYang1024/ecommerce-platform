package com.ecommerce.payment.controller;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ecommerce.common.config.JacksonConfig;
import com.ecommerce.common.exception.GlobalExceptionHandler;
import com.ecommerce.common.result.BusinessException;
import com.ecommerce.payment.common.PaymentErrorCode;
import com.ecommerce.payment.dto.response.SettlementVO;
import com.ecommerce.payment.service.SettlementService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.util.List;

import static org.hamcrest.Matchers.is;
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
        try (var context = new AnnotationConfigApplicationContext(JacksonConfig.class)) {
            var mapper = context.getBean(JsonMapper.class);
            mockMvc = MockMvcBuilders.standaloneSetup(new AdminSettlementController(settlementService))
                    .setControllerAdvice(new GlobalExceptionHandler())
                    .setMessageConverters(new JacksonJsonHttpMessageConverter(mapper))
                    .build();
        }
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
                .andExpect(jsonPath("$.code", is(200)))
                .andExpect(jsonPath("$.data.netAmount", is(123.45)));

        verify(settlementService, only()).generateSettlement(date);
    }

    @Test
    void shouldMapInvalidDateBusinessException() throws Exception {
        when(settlementService.generateSettlement("2024-02-30"))
                .thenThrow(new BusinessException(PaymentErrorCode.SETTLEMENT_DATE_INVALID));

        mockMvc.perform(post(URL).param("date", "2024-02-30"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code", is(50010008)));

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
                .andExpect(jsonPath("$.code", is(200)))
                .andExpect(jsonPath("$.data.current", is(Integer.toString(page))))
                .andExpect(jsonPath("$.data.size", is(Integer.toString(size))))
                .andExpect(jsonPath("$.data.total", is("15")))
                .andExpect(jsonPath("$.data.records[0].netAmount", is(123.45)));

        verify(settlementService, only()).listSettlements(page, size);
    }

    @ParameterizedTest
    @CsvSource({
            "page, abc",
            "page, 2147483648",
            "size, abc",
            "size, 2147483648"
    })
    void shouldRejectInvalidPagination(String parameter, String value) throws Exception {
        mockMvc.perform(get(URL).param(parameter, value))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code", is(400)))
                .andExpect(jsonPath("$.message").value("Invalid request parameter type"))
                .andExpect(jsonPath("$.data").doesNotHaveJsonPath());

        verifyNoInteractions(settlementService);
    }

    private SettlementVO settlement() {
        SettlementVO settlement = new SettlementVO();
        settlement.setNetAmount(new BigDecimal("123.45"));
        return settlement;
    }
}

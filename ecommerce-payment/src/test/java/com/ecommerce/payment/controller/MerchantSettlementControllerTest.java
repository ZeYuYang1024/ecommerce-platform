package com.ecommerce.payment.controller;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ecommerce.common.config.JacksonConfig;
import com.ecommerce.common.exception.GlobalExceptionHandler;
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
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.json.JsonMapper;

import java.time.LocalDate;
import java.util.Collections;

import static org.hamcrest.Matchers.is;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class MerchantSettlementControllerTest {

    @Mock
    private SettlementService settlementService;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        try (var context = new AnnotationConfigApplicationContext(JacksonConfig.class)) {
            var mapper = context.getBean(JsonMapper.class);
            mockMvc = MockMvcBuilders.standaloneSetup(new MerchantSettlementController(settlementService))
                    .setControllerAdvice(new GlobalExceptionHandler())
                    .setMessageConverters(new JacksonJsonHttpMessageConverter(mapper))
                    .build();
        }
    }

    @Test
    void shouldListMerchantSettlements() throws Exception {
        SettlementVO settlement = new SettlementVO();
        settlement.setSettlementDate(LocalDate.of(2026, 5, 15));
        Page<SettlementVO> page = new Page<>(1, 10, 1);
        page.setRecords(Collections.singletonList(settlement));
        when(settlementService.listByMerchant(2001L, 1, 10)).thenReturn(page);

        mockMvc.perform(get("/api/v1/admin/merchant/settlement")
                        .header("X-Merchant-Id", 2001L))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code", is(200)))
                .andExpect(jsonPath("$.data.records[0].settlementDate").value("2026-05-15"));

        verify(settlementService).listByMerchant(2001L, 1, 10);
    }

    @ParameterizedTest
    @CsvSource({
            "3101, 4202, 2, 15",
            "4202, 3101, 4, 23",
            "4294967297, 4202, 3, 17"
    })
    void shouldUseMerchantHeaderAndExplicitPagination(long headerId, long queryId, int page, int size)
            throws Exception {
        SettlementVO settlement = new SettlementVO();
        settlement.setId(501L);
        Page<SettlementVO> result = new Page<>(page, size, (long) (page - 1) * size + 1);
        result.setRecords(Collections.singletonList(settlement));
        when(settlementService.listByMerchant(headerId, page, size)).thenReturn(result);

        mockMvc.perform(get("/api/v1/admin/merchant/settlement")
                        .header("X-Merchant-Id", headerId)
                        .param("merchantId", Long.toString(queryId))
                        .param("page", Integer.toString(page))
                        .param("size", Integer.toString(size)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code", is(200)))
                .andExpect(jsonPath("$.data.current", is(Integer.toString(page))))
                .andExpect(jsonPath("$.data.size", is(Integer.toString(size))))
                .andExpect(jsonPath("$.data.records[0].id", is("501")));

        verify(settlementService).listByMerchant(headerId, page, size);
        verifyNoMoreInteractions(settlementService);
    }

    @Test
    void shouldRejectQueryMerchantIdWithoutHeader() throws Exception {
        mockMvc.perform(get("/api/v1/admin/merchant/settlement")
                        .param("merchantId", "3101"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code", is(400)));

        verifyNoInteractions(settlementService);
    }

    @ParameterizedTest
    @CsvSource({
            "invalid, 2, 15",
            "3101, invalid, 15",
            "3101, 2, invalid",
            "9223372036854775808, 2, 15",
            "3101, 2147483648, 15",
            "3101, 2, 2147483648"
    })
    void shouldReturnBadRequestForNonNumericOrOverflowingArguments(String header, String page, String size)
            throws Exception {
        mockMvc.perform(get("/api/v1/admin/merchant/settlement")
                        .header("X-Merchant-Id", header)
                        .param("page", page)
                        .param("size", size))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code", is(400)))
                .andExpect(jsonPath("$.message").value("Invalid request parameter type"))
                .andExpect(jsonPath("$.data").doesNotHaveJsonPath());

        verifyNoInteractions(settlementService);
    }
}

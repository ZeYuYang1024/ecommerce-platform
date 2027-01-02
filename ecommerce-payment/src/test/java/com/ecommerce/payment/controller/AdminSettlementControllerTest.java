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
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultMatcher;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.is;
import static org.mockito.Mockito.only;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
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
    void shouldForwardSingleBracketedDate() throws Exception {
        assertGeneration(post(URL).param("date[]", "2024-02-29"), "2024-02-29");
    }

    @ParameterizedTest
    @CsvSource({
            "date,   2024-02-29, date,   2024-02-28",
            "date[], 2024-02-29, date[], 2024-02-28",
            "date,   2024-02-29, date[], 2024-02-28",
            "date,   2024-02-29, date[], 2024-02-29",
            "date,   2024-02-29, date[], ''",
            "date,   '',         date,   ''",
            "date[], '',         date[], ''",
            "date,   '',         date[], 2024-02-29",
            "date,   '',         date[], ''"
    })
    void shouldRejectMultipleDates(String firstName, String first, String secondName, String second) throws Exception {
        mockMvc.perform(post(URL).param(firstName, first).param(secondName, second))
                .andExpect(status().isOk())
                .andExpect(content().json("""
                        {"code":50010008,"message":"请选择已结束的结算日期"}
                        """, JsonCompareMode.STRICT));

        verifyNoInteractions(settlementService);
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
                .andExpect(settlementAt("/data"));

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
                .andExpect(settlementAt("/data/records/0"));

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

    private static ResultMatcher settlementAt(String pointer) {
        var reader = JsonMapper.builder().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build().reader();
        return result -> {
            var body = reader.readTree(result.getResponse().getContentAsByteArray());
            JsonNode data = body.requiredAt(pointer);
            assertThat(data.required("id").stringValue()).isEqualTo("9007199254740993");
            assertThat(data.required("settlementDate").stringValue()).isEqualTo("2024-02-29");
            assertThat(data.required("statusText").stringValue()).isEqualTo("已确认");
            assertInteger(data, "totalOrderCount", 12);
            assertInteger(data, "totalPaymentCount", 10);
            assertInteger(data, "totalRefundCount", 3);
            assertInteger(data, "adjustmentCount", 2);
            assertInteger(data, "status", 1);
            assertAmount(data, "totalOrderAmount", "200.99");
            assertAmount(data, "totalPaymentAmount", "150.67");
            assertAmount(data, "totalRefundAmount", "30.22");
            assertAmount(data, "baseNetAmount", "120.45");
            assertAmount(data, "netAmount", "123.45");
        };
    }

    private static void assertInteger(JsonNode data, String field, int expected) {
        var value = data.required(field);
        assertThat(value.isIntegralNumber()).as(field).isTrue();
        assertThat(value.decimalValue()).as(field).isEqualByComparingTo(BigDecimal.valueOf(expected));
    }

    private static void assertAmount(JsonNode data, String field, String expected) {
        var value = data.required(field);
        assertThat(value.isNumber()).as(field).isTrue();
        assertThat(value.decimalValue()).as(field).isEqualByComparingTo(expected);
    }

    private SettlementVO settlement() {
        SettlementVO settlement = new SettlementVO();
        settlement.setId(9007199254740993L);
        settlement.setSettlementDate(LocalDate.of(2024, 2, 29));
        settlement.setTotalOrderCount(12);
        settlement.setTotalOrderAmount(new BigDecimal("200.99"));
        settlement.setTotalPaymentCount(10);
        settlement.setTotalPaymentAmount(new BigDecimal("150.67"));
        settlement.setTotalRefundCount(3);
        settlement.setTotalRefundAmount(new BigDecimal("30.22"));
        settlement.setAdjustmentCount(2);
        settlement.setStatus(1);
        settlement.setStatusText("已确认");
        settlement.setBaseNetAmount(new BigDecimal("120.45"));
        settlement.setNetAmount(new BigDecimal("123.45"));
        return settlement;
    }
}

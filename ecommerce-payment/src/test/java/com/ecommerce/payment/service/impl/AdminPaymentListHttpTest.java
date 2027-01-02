package com.ecommerce.payment.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ecommerce.common.config.JacksonConfig;
import com.ecommerce.payment.controller.AdminPaymentController;
import com.ecommerce.payment.entity.Payment;
import com.ecommerce.payment.mapper.PaymentMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.only;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class AdminPaymentListHttpTest {

    private static final Pattern STATUS_QUERY = Pattern.compile(
            "\\(status = #\\{ew\\.paramNameValuePairs\\.(\\w+)\\}\\) ORDER BY created_at DESC,id DESC");

    @BeforeAll
    static void initializePaymentMetadata() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), Payment.class);
    }

    @ParameterizedTest
    @CsvSource({
            ", 1, 10, 1, 已支付",
            "0, 2, 7, 0, 待支付",
            "1, 3, 11, 1, 已支付",
            "2, 2, 8, 2, 退款中",
            "3, 3, 9, 3, 已退款",
            "4, 4, 6, 4, 已关闭"
    })
    void shouldApplyAdminFiltersAndReturnRequestedPage(Integer filter, int page, int size,
                                                      int expectedStatus, String expectedText) throws Exception {
        PaymentMapper mapper = mock(PaymentMapper.class);
        PaymentServiceImpl service = new PaymentServiceImpl(mapper, null, null, null);
        MockMvc mvc;
        try (var context = new AnnotationConfigApplicationContext(JacksonConfig.class)) {
            mvc = MockMvcBuilders.standaloneSetup(new AdminPaymentController(service))
                    .setMessageConverters(new JacksonJsonHttpMessageConverter(context.getBean(JsonMapper.class)))
                    .build();
        }

        Payment payment = payment(filter == null ? 1 : filter);
        when(mapper.selectPage(any(), any())).thenAnswer(invocation -> {
            Page<Payment> requested = invocation.getArgument(0);
            assertEquals(page, requested.getCurrent());
            assertEquals(size, requested.getSize());
            assertQuery(invocation.getArgument(1), filter);
            requested.setTotal(42);
            requested.setRecords(List.of(payment));
            return requested;
        });

        var request = get("/api/v1/admin/payment");
        if (filter != null) {
            request.param("status", filter.toString())
                    .param("page", Integer.toString(page))
                    .param("size", Integer.toString(size));
        }
        var response = mvc.perform(request)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code", is(200)))
                .andExpect(jsonPath("$.data.current", is(Integer.toString(page))))
                .andExpect(jsonPath("$.data.size", is(Integer.toString(size))))
                .andExpect(jsonPath("$.data.total", is("42")))
                .andReturn().getResponse();

        assertPayment(response.getContentAsByteArray(), expectedStatus, expectedText);
        verify(mapper, only()).selectPage(any(), any());
    }

    private static Payment payment(int status) {
        Payment payment = new Payment();
        payment.setId(9007199254740993L);
        payment.setPaymentNo("PAY-042");
        payment.setOrderNo("ORD-073");
        payment.setUserId(9007199254740997L);
        payment.setAmount(new BigDecimal("123.45"));
        payment.setStatus(status);
        payment.setPayMethod("WECHAT");
        payment.setCreatedAt(LocalDateTime.of(2024, 2, 29, 9, 15, 23));
        if (status != 0) {
            payment.setPaidAt(LocalDateTime.of(2024, 2, 29, 10, 24, 36));
        }
        return payment;
    }

    private static void assertPayment(byte[] response, int expectedStatus, String expectedText) {
        var reader = JsonMapper.builder().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build().reader();
        var record = reader.readTree(response).requiredAt("/data/records/0");
        assertEquals("9007199254740993", record.required("id").stringValue());
        assertEquals("PAY-042", record.required("paymentNo").stringValue());
        assertEquals("ORD-073", record.required("orderNo").stringValue());
        assertEquals("9007199254740997", record.required("userId").stringValue());
        var amount = record.required("amount");
        assertTrue(amount.isNumber(), "amount");
        assertThat(amount.decimalValue()).as("amount").isEqualByComparingTo("123.45");
        var status = record.required("status");
        assertTrue(status.isIntegralNumber(), "status");
        assertThat(status.decimalValue()).as("status").isEqualByComparingTo(BigDecimal.valueOf(expectedStatus));
        assertEquals(expectedText, record.required("statusText").stringValue());
        assertEquals("WECHAT", record.required("payMethod").stringValue());
        assertEquals("2024-02-29 09:15:23", record.required("createdAt").stringValue());
        var paidAt = record.required("paidAt");
        if (expectedStatus == 0) {
            assertTrue(paidAt.isNull(), "paidAt");
        } else {
            assertEquals("2024-02-29 10:24:36", paidAt.stringValue());
        }
    }

    private static void assertQuery(LambdaQueryWrapper<Payment> wrapper, Integer filter) {
        String sql = wrapper.getSqlSegment().trim().replaceAll("\\s+", " ").replaceAll(" *, *", ",");
        if (filter == null) {
            assertEquals("ORDER BY created_at DESC,id DESC", sql);
            assertTrue(wrapper.getParamNameValuePairs().isEmpty());
            return;
        }
        var match = STATUS_QUERY.matcher(sql);
        assertTrue(match.matches(), sql);
        assertEquals(filter, wrapper.getParamNameValuePairs().get(match.group(1)));
    }
}

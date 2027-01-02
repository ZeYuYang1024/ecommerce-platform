package com.ecommerce.payment.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ecommerce.payment.controller.AdminPaymentController;
import com.ecommerce.payment.entity.Payment;
import com.ecommerce.payment.mapper.PaymentMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;
import java.util.regex.Pattern;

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
    @CsvSource({", 1, 10", "0, 2, 7", "1, 3, 11"})
    void shouldApplyAdminFiltersAndReturnRequestedPage(Integer filter, int page, int size) throws Exception {
        PaymentMapper mapper = mock(PaymentMapper.class);
        PaymentServiceImpl service = new PaymentServiceImpl(mapper, null, null, null);
        var mvc = MockMvcBuilders.standaloneSetup(new AdminPaymentController(service)).build();

        Payment payment = new Payment();
        payment.setPaymentNo("PAY-042");
        payment.setStatus(filter == null ? 1 : filter);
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
        mvc.perform(request)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.current").value(page))
                .andExpect(jsonPath("$.data.size").value(size))
                .andExpect(jsonPath("$.data.total").value(42))
                .andExpect(jsonPath("$.data.records[0].paymentNo").value("PAY-042"))
                .andExpect(jsonPath("$.data.records[0].status").value(payment.getStatus()));

        verify(mapper, only()).selectPage(any(), any());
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

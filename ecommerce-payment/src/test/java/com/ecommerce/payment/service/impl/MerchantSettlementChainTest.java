package com.ecommerce.payment.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.ecommerce.common.result.Result;
import com.ecommerce.payment.client.OrderClient;
import com.ecommerce.payment.controller.MerchantSettlementController;
import com.ecommerce.payment.entity.Payment;
import com.ecommerce.payment.entity.Refund;
import com.ecommerce.payment.mapper.PaymentMapper;
import com.ecommerce.payment.mapper.RefundMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class MerchantSettlementChainTest {
    private static final Pattern PARAM = Pattern.compile("#\\{ew\\.paramNameValuePairs\\.(\\w+)}");

    @Mock private OrderClient orderClient;
    @Mock private PaymentMapper paymentMapper;
    @Mock private RefundMapper refundMapper;
    @Captor private ArgumentCaptor<LambdaQueryWrapper<Payment>> payments;
    @Captor private ArgumentCaptor<LambdaQueryWrapper<Refund>> refunds;
    @InjectMocks private SettlementServiceImpl service;

    @BeforeAll
    static void initLambdaMetadata() {
        var assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, Payment.class);
        TableInfoHelper.initTableInfo(assistant, Refund.class);
    }

    @Test
    void isolatesMerchantOrdersAcrossConsecutiveRequests() throws Exception {
        var mvc = MockMvcBuilders.standaloneSetup(new MerchantSettlementController(service)).build();
        var ordersA = List.of("A-42", "A-17");
        var ordersB = List.of("B-12", "B-39");
        when(orderClient.listOrderNosByMerchant(3101L)).thenReturn(Result.ok(ordersA));
        when(orderClient.listOrderNosByMerchant(4202L)).thenReturn(Result.ok(ordersB));
        when(orderClient.listOrderNosByMerchant(5303L)).thenReturn(Result.ok(List.of()));

        assertRequest(mvc, 3101L, 4202L, ordersA);
        assertRequest(mvc, 4202L, 3101L, ordersB);
        assertRequest(mvc, 5303L, 3101L, List.of());
    }

    private void assertRequest(MockMvc mvc, long headerId, long queryId, List<String> orders) throws Exception {
        clearInvocations(orderClient, paymentMapper, refundMapper);
        mvc.perform(get("/api/v1/admin/merchant/settlement")
                        .header("X-Merchant-Id", headerId)
                        .param("merchantId", Long.toString(queryId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.total").value(0))
                .andExpect(jsonPath("$.data.records").isArray())
                .andExpect(jsonPath("$.data.records").isEmpty());

        verify(orderClient).listOrderNosByMerchant(headerId);
        if (orders.isEmpty()) {
            verifyNoInteractions(paymentMapper, refundMapper);
        } else {
            verify(paymentMapper).selectList(payments.capture());
            verify(refundMapper).selectList(refunds.capture());
            assertFilters(payments.getValue(), orders, "status IN (?,?)", List.of(1, 3));
            assertFilters(refunds.getValue(), orders, "status = ?", List.of(1));
        }
        verifyNoMoreInteractions(orderClient, paymentMapper, refundMapper);
    }

    private static void assertFilters(LambdaQueryWrapper<?> wrapper, List<String> orders,
                                      String statusClause, List<Integer> statuses) {
        String sql = wrapper.getSqlSegment();
        assertThat(sql).doesNotContainPattern("(?i)\\bOR\\b");
        String[] clauses = sql.replaceFirst("^\\(", "").replaceFirst("\\)$", "").split(" AND ");
        assertThat(clauses).hasSize(2);
        assertBindings(wrapper, clauses, "order_no IN (?,?)", orders);
        assertBindings(wrapper, clauses, statusClause, statuses);
    }

    private static void assertBindings(LambdaQueryWrapper<?> wrapper, String[] clauses,
                                       String predicate, List<?> expected) {
        assertThat(clauses).filteredOn(clause -> PARAM.matcher(clause).replaceAll("?").equals(predicate))
                .as(predicate).singleElement().satisfies(clause -> {
                    var values = PARAM.matcher(clause).results()
                            .map(match -> wrapper.getParamNameValuePairs().get(match.group(1)))
                            .toList();
                    assertThat(values).containsExactlyInAnyOrderElementsOf(expected);
                });
    }
}

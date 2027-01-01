package com.ecommerce.payment.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.ecommerce.common.result.Result;
import com.ecommerce.payment.client.OrderClient;
import com.ecommerce.payment.entity.Payment;
import com.ecommerce.payment.entity.Refund;
import com.ecommerce.payment.mapper.PaymentMapper;
import com.ecommerce.payment.mapper.RefundMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class MerchantSettlementFilterTest {
    private static final long MERCHANT_ID = 2001L;
    private static final List<String> ORDERS = List.of("ORD-42", "ORD-17");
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
    void restrictsBothQueriesToMerchantOrdersAndEligibleStatuses() {
        when(orderClient.listOrderNosByMerchant(MERCHANT_ID)).thenReturn(Result.ok(ORDERS));

        service.listByMerchant(MERCHANT_ID, 1, 10);

        verify(orderClient).listOrderNosByMerchant(MERCHANT_ID);
        verify(paymentMapper).selectList(payments.capture());
        verify(refundMapper).selectList(refunds.capture());
        assertFilters(payments.getValue(), "status IN (?,?)", List.of(1, 3));
        assertFilters(refunds.getValue(), "status = ?", List.of(1));
    }

    private static void assertFilters(LambdaQueryWrapper<?> wrapper, String statusClause, List<Integer> statuses) {
        String sql = wrapper.getSqlSegment();
        assertThat(sql).doesNotContainPattern("(?i)\\bOR\\b");
        String[] clauses = sql.replaceFirst("^\\(", "").replaceFirst("\\)$", "").split(" AND ");
        assertThat(clauses).hasSize(2);
        assertBindings(wrapper, clauses, "order_no IN (?,?)", ORDERS);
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

    @ParameterizedTest
    @MethodSource("com.ecommerce.payment.service.impl.MerchantOrderScopeTest#emptyResponses")
    void skipsQueriesWhenMerchantHasNoOrders(Result<List<String>> response) {
        when(orderClient.listOrderNosByMerchant(MERCHANT_ID)).thenReturn(response);
        assertEmptyWithoutQueries();
    }

    @Test
    void skipsQueriesWhenOrderLookupFails() {
        when(orderClient.listOrderNosByMerchant(MERCHANT_ID)).thenThrow(new IllegalStateException("offline"));
        assertEmptyWithoutQueries();
    }

    private void assertEmptyWithoutQueries() {
        var page = service.listByMerchant(MERCHANT_ID, 2, 10);

        verify(orderClient).listOrderNosByMerchant(MERCHANT_ID);
        assertThat(page.getCurrent()).isEqualTo(2);
        assertThat(page.getSize()).isEqualTo(10);
        assertThat(page.getTotal()).isZero();
        assertThat(page.getRecords()).isEmpty();
        verifyNoInteractions(paymentMapper, refundMapper);
    }
}

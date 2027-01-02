package com.ecommerce.payment.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ecommerce.payment.entity.DailySettlement;
import com.ecommerce.payment.entity.SettlementAdjustment;
import com.ecommerce.payment.mapper.DailySettlementMapper;
import com.ecommerce.payment.mapper.SettlementAdjustmentMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SettlementListQueryTest {
    @Mock private DailySettlementMapper settlements;
    @Mock private SettlementAdjustmentMapper adjustments;
    @InjectMocks private SettlementServiceImpl service;
    @Captor private ArgumentCaptor<LambdaQueryWrapper<DailySettlement>> historyQuery;
    @Captor private ArgumentCaptor<LambdaQueryWrapper<SettlementAdjustment>> adjustmentQuery;

    @BeforeAll
    static void initTables() {
        var assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, DailySettlement.class);
        TableInfoHelper.initTableInfo(assistant, SettlementAdjustment.class);
    }

    @Test
    void requestsOnlyPastDatesNewestFirstAndPreservesPagination() {
        when(settlements.selectPage(any(), any())).thenAnswer(call -> {
            Page<DailySettlement> page = call.getArgument(0);
            assertThat(page.getCurrent()).isEqualTo(3);
            assertThat(page.getSize()).isEqualTo(7);
            return page.setTotal(15).setRecords(List.of(settlement(42)));
        });

        LocalDate before = LocalDate.now();
        var result = service.listSettlements(3, 7);
        LocalDate after = LocalDate.now();

        verify(settlements).selectPage(any(), historyQuery.capture());
        var dates = bindings(historyQuery.getValue(), "(settlement_date < ?) ORDER BY settlement_date DESC");
        assertThat(dates).singleElement().isInstanceOfSatisfying(LocalDate.class,
                date -> assertThat(date).isBetween(before, after));
        assertThat(result.getCurrent()).isEqualTo(3);
        assertThat(result.getSize()).isEqualTo(7);
        assertThat(result.getTotal()).isEqualTo(15);
        assertThat(result.getRecords()).hasSize(1);
    }

    @Test
    void batchesOnlyPageIdsAndUsesEachSettlementsLatestAdjustment() {
        when(settlements.selectPage(any(), any())).thenAnswer(call -> {
            Page<DailySettlement> page = call.getArgument(0);
            return page.setTotal(9).setRecords(List.of(settlement(42), settlement(17)));
        });
        when(adjustments.selectList(any())).thenReturn(List.of(
                adjustment(1, 42, 100, 5),
                adjustment(2, 17, 230, 20),
                adjustment(3, 42, 180, 10)));

        var rows = service.listSettlements(2, 2).getRecords();

        verify(adjustments).selectList(adjustmentQuery.capture());
        verifyNoMoreInteractions(adjustments);
        assertThat(bindings(adjustmentQuery.getValue(), "(settlement_id IN (?,?)) ORDER BY id ASC"))
                .containsExactlyInAnyOrder(42L, 17L);
        assertThat(rows).extracting(row -> row.getId()).containsExactly(42L, 17L);
        assertThat(rows.getFirst().getAdjustmentCount()).isEqualTo(2);
        assertThat(rows.getFirst().getNetAmount()).isEqualByComparingTo("170");
        assertThat(rows.getLast().getAdjustmentCount()).isEqualTo(1);
        assertThat(rows.getLast().getNetAmount()).isEqualByComparingTo("210");
    }

    @Test
    void skipsAdjustmentsForEmptyPage() {
        when(settlements.selectPage(any(), any())).thenAnswer(call -> call.getArgument(0));
        assertThat(service.listSettlements(2, 7).getRecords()).isEmpty();
        verifyNoInteractions(adjustments);
    }

    private static List<Object> bindings(LambdaQueryWrapper<?> query, String expectedSql) {
        String sql = query.getSqlSegment();
        var parameter = Pattern.compile("#\\{ew\\.paramNameValuePairs\\.(\\w+)\\}");
        assertThat(parameter.matcher(sql).replaceAll("?")).isEqualToNormalizingWhitespace(expectedSql);
        return parameter.matcher(sql).results()
                .map(match -> query.getParamNameValuePairs().get(match.group(1))).toList();
    }

    private static DailySettlement settlement(long id) {
        var row = new DailySettlement();
        row.setId(id);
        row.setStatus(1);
        return row;
    }

    private static SettlementAdjustment adjustment(long id, long settlementId, long paid, long refunded) {
        var row = new SettlementAdjustment();
        row.setId(id);
        row.setSettlementId(settlementId);
        row.setTotalPaymentAmount(BigDecimal.valueOf(paid));
        row.setTotalRefundAmount(BigDecimal.valueOf(refunded));
        return row;
    }
}

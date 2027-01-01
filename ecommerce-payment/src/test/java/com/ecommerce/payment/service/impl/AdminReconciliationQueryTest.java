package com.ecommerce.payment.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ecommerce.payment.client.OrderClient;
import com.ecommerce.payment.dto.response.ReconciliationVO;
import com.ecommerce.payment.entity.Reconciliation;
import com.ecommerce.payment.entity.ReconciliationDetail;
import com.ecommerce.payment.mapper.PaymentMapper;
import com.ecommerce.payment.mapper.ReconciliationDetailMapper;
import com.ecommerce.payment.mapper.ReconciliationMapper;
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

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AdminReconciliationQueryTest {
    @Mock private ReconciliationMapper batches;
    @Mock private ReconciliationDetailMapper details;
    @Mock private PaymentMapper payments;
    @Mock private OrderClient orders;
    @Mock private RefundMapper refunds;
    @InjectMocks private ReconciliationServiceImpl service;

    @Captor private ArgumentCaptor<Page<Reconciliation>> page;
    @Captor private ArgumentCaptor<LambdaQueryWrapper<Reconciliation>> batchQuery;
    @Captor private ArgumentCaptor<LambdaQueryWrapper<ReconciliationDetail>> detailQuery;

    @BeforeAll
    static void initializeMetadata() {
        MybatisConfiguration configuration = new MybatisConfiguration();
        for (Class<?> type : List.of(Reconciliation.class, ReconciliationDetail.class)) {
            TableInfoHelper.initTableInfo(new MapperBuilderAssistant(configuration, type.getName()), type);
        }
    }

    @Test
    void listsBatchesNewestFirstWithoutLoadingDetails() {
        Reconciliation newest = batch(81L);
        Reconciliation older = batch(92L);
        older.setCreatedAt(newest.getCreatedAt().minusHours(1));
        older.setStatus(0);
        Page<ReconciliationVO> result = queryPage(3, 7, 16, List.of(newest, older));

        assertThat(result.getRecords()).extracting(ReconciliationVO::getId).containsExactly(81L, 92L);
        assertThat(result.getRecords()).extracting(ReconciliationVO::getStatusText)
                .containsExactly("已完成", "进行中");
        assertThat(result.getRecords().get(0)).usingRecursiveComparison()
                .ignoringFields("statusText", "details").isEqualTo(newest);
        assertThat(result.getRecords()).allSatisfy(record -> assertThat(record.getDetails()).isNull());
    }

    @Test
    void retainsTotalBeyondLastPage() {
        assertThat(queryPage(5, 8, 23, List.of()).getRecords()).isEmpty();
    }

    private Page<ReconciliationVO> queryPage(int current, int size, long total, List<Reconciliation> rows) {
        Page<Reconciliation> response = new Page<>(current, size, total);
        response.setRecords(rows);
        when(batches.selectPage(any(), any())).thenReturn(response);

        Page<ReconciliationVO> result = service.listReconciliations(current, size);

        verify(batches).selectPage(page.capture(), batchQuery.capture());
        verifyNoMoreInteractions(batches);
        verifyNoInteractions(details);
        assertThat(page.getValue().getCurrent()).isEqualTo(current);
        assertThat(page.getValue().getSize()).isEqualTo(size);
        assertThat(batchQuery.getValue().getSqlSegment().trim()).isEqualTo("ORDER BY created_at DESC,id DESC");
        assertThat(result.getCurrent()).isEqualTo(current);
        assertThat(result.getSize()).isEqualTo(size);
        assertThat(result.getTotal()).isEqualTo(total);
        return result;
    }

    @Test
    void loadsOnlyDetailsBoundToRequestedBatch() {
        long id = 741L;
        ReconciliationDetail row = new ReconciliationDetail();
        row.setId(901L);
        row.setReconciliationId(id);
        row.setRecordType("PAYMENT");
        row.setOrderNo("ORD-101");
        row.setPaymentNo("PAY-203");
        row.setAmount(new BigDecimal("35.25"));
        row.setRecordStatus(1);
        row.setMatchStatus("UNMATCHED");
        row.setDiffReason("金额不一致");
        when(batches.selectById(id)).thenReturn(batch(id));
        when(details.selectList(any())).thenReturn(List.of(row));

        ReconciliationVO result = service.getReconciliationDetail(id);

        verify(batches).selectById(id);
        verify(details).selectList(detailQuery.capture());
        verifyNoMoreInteractions(batches, details);
        LambdaQueryWrapper<ReconciliationDetail> query = detailQuery.getValue();
        String sql = query.getSqlSegment().trim();
        Matcher binding = Pattern.compile("\\(reconciliation_id = #\\{ew\\.paramNameValuePairs\\.(\\w+)}\\)")
                .matcher(sql);
        assertThat(binding.matches()).as("detail predicate %s", sql).isTrue();
        assertThat(query.getParamNameValuePairs()).containsEntry(binding.group(1), id);
        assertThat(result.getId()).isEqualTo(id);
        assertThat(result.getDetails()).singleElement().usingRecursiveComparison().isEqualTo(row);
    }

    @Test
    void skipsDetailQueryForMissingBatch() {
        when(batches.selectById(404L)).thenReturn(null);
        assertThat(service.getReconciliationDetail(404L)).isNull();
        verify(batches).selectById(404L);
        verifyNoInteractions(details);
    }

    private static Reconciliation batch(long id) {
        Reconciliation batch = new Reconciliation();
        batch.setId(id);
        batch.setBatchNo("REC-" + id);
        batch.setCreatedAt(LocalDateTime.of(2026, 6, 3, 10, 0));
        batch.setStartDate(batch.getCreatedAt().minusDays(2));
        batch.setEndDate(batch.getCreatedAt().minusDays(1));
        batch.setTotalOrderCount(12);
        batch.setTotalPaymentCount(9);
        batch.setMatchedCount(7);
        batch.setUnmatchedCount(3);
        batch.setProcessingCount(2);
        batch.setStatus(1);
        return batch;
    }
}

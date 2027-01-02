package com.ecommerce.payment.service.impl;

import com.ecommerce.common.dto.ReconOrderVO;
import com.ecommerce.common.result.Result;
import com.ecommerce.payment.client.OrderClient;
import com.ecommerce.payment.dto.response.ReconciliationVO;
import com.ecommerce.payment.entity.Payment;
import com.ecommerce.payment.entity.Reconciliation;
import com.ecommerce.payment.entity.ReconciliationDetail;
import com.ecommerce.payment.mapper.PaymentMapper;
import com.ecommerce.payment.mapper.RefundMapper;
import com.ecommerce.payment.mapper.ReconciliationDetailMapper;
import com.ecommerce.payment.mapper.ReconciliationMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.*;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ReconciliationBatchScopeTest {

    @Mock private ReconciliationMapper reconciliationMapper;
    @Mock private ReconciliationDetailMapper detailMapper;
    @Mock private PaymentMapper paymentMapper;
    @Mock private RefundMapper refundMapper;
    @Mock private OrderClient orderClient;
    @InjectMocks private ReconciliationServiceImpl service;

    @Captor private ArgumentCaptor<List<String>> requests;
    private final List<String> numbers = IntStream.rangeClosed(100, 200)
            .mapToObj(i -> "ORD" + i).toList();

    @BeforeEach
    void setUp() {
        when(orderClient.getOrdersForRecon(any(), any())).thenReturn(Result.ok(List.of()));
        when(paymentMapper.selectList(any())).thenReturn(numbers.stream().sorted(Comparator.reverseOrder())
                .map(no -> {
                    Payment payment = new Payment();
                    payment.setOrderNo(no);
                    payment.setAmount(BigDecimal.TEN);
                    payment.setStatus(1);
                    return payment;
                }).toList());
    }

    private ReconOrderVO order(String no) {
        ReconOrderVO row = new ReconOrderVO();
        row.setOrderNo(no);
        row.setAmount(BigDecimal.TEN);
        row.setStatus(1);
        return row;
    }

    private ReconciliationVO runWithSecondBatch(List<ReconOrderVO> second) {
        when(orderClient.getOrdersByNumberForRecon(anyList()))
                .thenReturn(Result.ok(numbers.subList(0, 100).stream().map(this::order).toList()))
                .thenReturn(Result.ok(second));

        ReconciliationVO result = service.runReconciliation();
        verify(orderClient, times(2)).getOrdersByNumberForRecon(requests.capture());
        assertThat(requests.getAllValues()).containsExactly(numbers.subList(0, 100), List.of("ORD200"));
        return result;
    }

    private void assertRejected(ReconOrderVO invalid) {
        ReconciliationVO result = runWithSecondBatch(Arrays.asList(order("ORD200"), invalid));
        assertThat(result.getStatus()).isEqualTo(2);
        assertThat(result.getFailureReason()).isEqualTo("订单数据读取失败，请重跑对账");
        ArgumentCaptor<Reconciliation> batch = ArgumentCaptor.forClass(Reconciliation.class);
        verify(reconciliationMapper).insert(batch.capture());
        assertThat(batch.getValue().getStatus()).isEqualTo(2);
        assertThat(batch.getValue().getFailureReason()).isEqualTo(result.getFailureReason());
        verifyNoInteractions(detailMapper);
    }

    @Test
    void rejectsOverwriteFromSecondBatch() {
        ReconOrderVO replacement = order("ORD100");
        replacement.setAmount(BigDecimal.ONE);
        assertRejected(replacement);
    }

    @Test
    void rejectsUnknownNumber() {
        assertRejected(order("UNKNOWN"));
    }

    @Test
    void rejectsNullRow() {
        assertRejected(null);
    }

    @Test
    void rejectsNullNumber() {
        assertRejected(order(null));
    }

    @Test
    void matchesBothBatches() {
        ReconciliationVO result = runWithSecondBatch(List.of(order("ORD200")));
        assertThat(result.getStatus()).isEqualTo(1);
        assertThat(result.getMatchedCount()).isEqualTo(101);
        assertThat(result.getUnmatchedCount()).isZero();
        verify(detailMapper, times(101)).insert(any(ReconciliationDetail.class));
    }

    @Test
    void emptySecondBatchLeavesPaymentOnly() {
        ReconciliationVO result = runWithSecondBatch(List.of());
        assertThat(result.getStatus()).isEqualTo(1);
        assertThat(result.getMatchedCount()).isEqualTo(100);
        assertThat(result.getUnmatchedCount()).isOne();
        verify(detailMapper).insert(argThat((ReconciliationDetail row) ->
                "ORD200".equals(row.getOrderNo()) && "PAYMENT_ONLY".equals(row.getMatchStatus())));
    }

    @Test
    void doesNotRetryFailedBatchInsertOnInvalidResponse() {
        when(orderClient.getOrdersByNumberForRecon(anyList())).thenReturn(null);
        IllegalStateException failure = new IllegalStateException("insert failed");
        when(reconciliationMapper.insert(any(Reconciliation.class))).thenThrow(failure);

        assertThatThrownBy(service::runReconciliation).isSameAs(failure);
        verify(reconciliationMapper).insert(any(Reconciliation.class));
        verifyNoInteractions(detailMapper);
    }
}

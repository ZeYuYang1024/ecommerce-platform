package com.ecommerce.payment.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ecommerce.common.dto.ReconOrderVO;
import com.ecommerce.common.result.Result;
import com.ecommerce.payment.client.OrderClient;
import com.ecommerce.payment.dto.response.ReconciliationVO;
import com.ecommerce.payment.entity.Payment;
import com.ecommerce.payment.entity.Reconciliation;
import com.ecommerce.payment.entity.ReconciliationDetail;
import com.ecommerce.payment.entity.Refund;
import com.ecommerce.payment.mapper.PaymentMapper;
import com.ecommerce.payment.mapper.ReconciliationDetailMapper;
import com.ecommerce.payment.mapper.ReconciliationMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.*;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ReconciliationServiceImplTest {

    @Mock private ReconciliationMapper reconciliationMapper;
    @Mock private ReconciliationDetailMapper detailMapper;
    @Mock private PaymentMapper paymentMapper;
    @Mock private com.ecommerce.payment.mapper.RefundMapper refundMapper;
    @Mock private OrderClient orderClient;
    @InjectMocks private ReconciliationServiceImpl service;

    @Captor private ArgumentCaptor<LambdaQueryWrapper<Reconciliation>> batchQuery;

    @BeforeAll
    static void initializeBatchMetadata() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(),
                Reconciliation.class.getName()), Reconciliation.class);
    }

    private Payment payment1, payment2;

    private enum OrderScopeFailure {
        ERROR_WITH_DATA, NULL_RESPONSE, NULL_DATA, EMPTY_LIST, CLIENT_EXCEPTION
    }

    private void stubOrderScope(OrderScopeFailure failure) {
        var lookup = when(orderClient.listOrderNosByMerchant(2001L));
        switch (failure) {
            case ERROR_WITH_DATA -> {
                Result<List<String>> response = Result.fail(500, "order lookup failed");
                response.setData(List.of("ORD001"));
                lookup.thenReturn(response);
            }
            case NULL_RESPONSE -> lookup.thenReturn(null);
            case NULL_DATA -> lookup.thenReturn(Result.ok());
            case EMPTY_LIST -> lookup.thenReturn(Result.ok(List.of()));
            case CLIENT_EXCEPTION -> lookup.thenThrow(new IllegalStateException("offline"));
        }
    }

    @BeforeEach
    void setUp() {
        payment1 = new Payment();
        payment1.setId(1L); payment1.setPaymentNo("PAY001"); payment1.setOrderNo("ORD001");
        payment1.setAmount(new BigDecimal("100.00")); payment1.setStatus(1);

        payment2 = new Payment();
        payment2.setId(2L); payment2.setPaymentNo("PAY002"); payment2.setOrderNo("ORD002");
        payment2.setAmount(new BigDecimal("200.00")); payment2.setStatus(1);
    }

    @Nested
    class RunReconciliationTests {
        @Test
        void shouldMatchAllWhenAmountsEqual() {
            when(paymentMapper.selectList(any(LambdaQueryWrapper.class)))
                    .thenReturn(Arrays.asList(payment1, payment2));
            List<ReconOrderVO> orders = Arrays.asList(
                    buildOrder("ORD001", new BigDecimal("100.00"), 1),
                    buildOrder("ORD002", new BigDecimal("200.00"), 1));
            when(orderClient.getOrdersForRecon(any(), any())).thenReturn(Result.ok(orders));
            when(reconciliationMapper.insert(any(Reconciliation.class))).thenReturn(1);
            when(detailMapper.insert(any(ReconciliationDetail.class))).thenReturn(1);

            ReconciliationVO vo = service.runReconciliation();
            assertThat(vo.getMatchedCount()).isEqualTo(2);
            assertThat(vo.getUnmatchedCount()).isEqualTo(0);
            assertThat(vo.getStatus()).isEqualTo(1);
        }

        @Test
        void shouldDetectAmountMismatch() {
            when(paymentMapper.selectList(any(LambdaQueryWrapper.class)))
                    .thenReturn(Collections.singletonList(payment1));
            List<ReconOrderVO> orders = Collections.singletonList(
                    buildOrder("ORD001", new BigDecimal("999.00"), 1));
            when(orderClient.getOrdersForRecon(any(), any())).thenReturn(Result.ok(orders));
            when(reconciliationMapper.insert(any(Reconciliation.class))).thenReturn(1);
            when(detailMapper.insert(any(ReconciliationDetail.class))).thenReturn(1);

            ReconciliationVO vo = service.runReconciliation();
            assertThat(vo.getUnmatchedCount()).isGreaterThan(0);
        }

        @Test
        void shouldDetectOrderOnly() {
            when(paymentMapper.selectList(any(LambdaQueryWrapper.class)))
                    .thenReturn(Collections.emptyList());
            List<ReconOrderVO> orders = Collections.singletonList(
                    buildOrder("ORD_ONLY", new BigDecimal("50.00"), 1));
            when(orderClient.getOrdersForRecon(any(), any())).thenReturn(Result.ok(orders));
            when(reconciliationMapper.insert(any(Reconciliation.class))).thenReturn(1);
            when(detailMapper.insert(any(ReconciliationDetail.class))).thenReturn(1);

            ReconciliationVO vo = service.runReconciliation();
            assertThat(vo.getUnmatchedCount()).isGreaterThan(0);
        }

        @Test
        void shouldDetectPaymentOnly() {
            when(paymentMapper.selectList(any(LambdaQueryWrapper.class)))
                    .thenReturn(Collections.singletonList(payment1));
            when(orderClient.getOrdersForRecon(any(), any())).thenReturn(Result.ok(Collections.emptyList()));
            when(orderClient.getOrdersByNumberForRecon(List.of("ORD001"))).thenReturn(Result.ok(List.of()));
            when(reconciliationMapper.insert(any(Reconciliation.class))).thenReturn(1);
            when(detailMapper.insert(any(ReconciliationDetail.class))).thenReturn(1);

            ReconciliationVO vo = service.runReconciliation();
            assertThat(vo.getUnmatchedCount()).isGreaterThan(0);
        }

        @Test
        void shouldRecordSourceFailureWithoutCreatingDiscrepancies() {
            when(orderClient.getOrdersForRecon(any(), any())).thenThrow(new RuntimeException("timeout"));
            when(reconciliationMapper.insert(any(Reconciliation.class))).thenReturn(1);

            ReconciliationVO vo = service.runReconciliation();
            assertThat(vo.getStatus()).isEqualTo(2);
            assertThat(vo.getUnmatchedCount()).isZero();
            assertThat(vo.getFailureReason()).isNotBlank();
            verifyNoInteractions(detailMapper);
        }

        @Test
        void countsStateMismatchOnceAndLeavesUnpaidOrdersOutOfDiscrepancies() {
            when(paymentMapper.selectList(any())).thenReturn(List.of(payment1));
            when(orderClient.getOrdersForRecon(any(), any())).thenReturn(Result.ok(List.of(
                    buildOrder("ORD001", new BigDecimal("100.00"), 4),
                    buildOrder("ORD_UNPAID", new BigDecimal("100.00"), 0))));

            ReconciliationVO result = service.runReconciliation();

            assertThat(result.getMatchedCount()).isZero();
            assertThat(result.getUnmatchedCount()).isEqualTo(1);
            verify(detailMapper).insert(argThat((ReconciliationDetail row) ->
                    "NOT_REQUIRED".equals(row.getMatchStatus())));
        }

        @Test
        void cancelledOrderWithFullCompensationRefundShouldMatch() {
            payment1.setStatus(3);
            Refund refund = new Refund();
            refund.setOrderNo("ORD001");
            refund.setAmount(new BigDecimal("100.00"));
            refund.setStatus(1);
            when(paymentMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(payment1));
            when(refundMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(refund), List.of(refund));
            when(orderClient.getOrdersForRecon(any(), any())).thenReturn(Result.ok(List.of(
                    buildOrder("ORD001", new BigDecimal("100.00"), 4))));
            when(reconciliationMapper.insert(any(Reconciliation.class))).thenReturn(1);
            when(detailMapper.insert(any(ReconciliationDetail.class))).thenReturn(1);

            ReconciliationVO result = service.runReconciliation();

            assertThat(result.getMatchedCount()).isEqualTo(1);
            assertThat(result.getUnmatchedCount()).isZero();
            verify(detailMapper).insert(argThat((ReconciliationDetail detail) ->
                    "MATCHED".equals(detail.getMatchStatus())));
        }

        @Test
        void shouldHandleEmptyPaymentAndOrder() {
            when(paymentMapper.selectList(any(LambdaQueryWrapper.class)))
                    .thenReturn(Collections.emptyList());
            when(orderClient.getOrdersForRecon(any(), any())).thenReturn(Result.ok(Collections.emptyList()));
            when(reconciliationMapper.insert(any(Reconciliation.class))).thenReturn(1);

            ReconciliationVO vo = service.runReconciliation();
            assertThat(vo.getTotalOrderCount()).isEqualTo(0);
            assertThat(vo.getTotalPaymentCount()).isEqualTo(0);
            assertThat(vo.getMatchedCount()).isEqualTo(0);
        }
    }

    @Nested
    class ListTests {
        private void verifyBatchOrder() {
            verify(reconciliationMapper).selectList(batchQuery.capture());
            assertThat(batchQuery.getValue().getSqlSegment().trim()).isEqualTo("ORDER BY created_at DESC,id DESC");
        }

        @Test
        void shouldListReconciliations() {
            Reconciliation r = new Reconciliation();
            r.setId(1L); r.setBatchNo("REC001"); r.setStatus(1);
            when(reconciliationMapper.selectList(any(LambdaQueryWrapper.class)))
                    .thenReturn(Collections.singletonList(r));
            List<ReconciliationVO> list = service.listReconciliations();
            verifyBatchOrder();
            assertThat(list).hasSize(1);
            assertThat(list.get(0).getStatusText()).isEqualTo("已完成");
        }

        @Test
        void shouldReturnEmptyListWhenNoRecords() {
            when(reconciliationMapper.selectList(any(LambdaQueryWrapper.class)))
                    .thenReturn(Collections.emptyList());
            assertThat(service.listReconciliations()).isEmpty();
        }

        @ParameterizedTest
        @EnumSource(OrderScopeFailure.class)
        void shouldRejectReconciliationListOnFailedOrderScope(OrderScopeFailure failure) {
            stubOrderScope(failure);

            var page = service.listByMerchant(2001L, 3, 17);

            verify(orderClient).listOrderNosByMerchant(2001L);
            verifyNoInteractions(reconciliationMapper, detailMapper);
            assertThat(page.getCurrent()).isEqualTo(3);
            assertThat(page.getSize()).isEqualTo(17);
            assertThat(page.getTotal()).isZero();
            assertThat(page.getRecords()).isEmpty();
        }

        @Test
        void shouldListReconciliationsByMerchant() {
            Reconciliation reconciliation = new Reconciliation();
            reconciliation.setId(1L);
            reconciliation.setBatchNo("REC001");
            reconciliation.setStatus(1);
            when(orderClient.listOrderNosByMerchant(2001L)).thenReturn(Result.ok(List.of("ORD001")));
            when(reconciliationMapper.selectList(any(LambdaQueryWrapper.class)))
                    .thenReturn(Collections.singletonList(reconciliation));

            ReconciliationDetail detail = new ReconciliationDetail();
            detail.setId(1L);
            detail.setReconciliationId(1L);
            detail.setOrderNo("ORD001");
            detail.setRecordType("ORDER");
            detail.setMatchStatus("MATCHED");
            when(detailMapper.selectList(any(LambdaQueryWrapper.class)))
                    .thenReturn(Collections.singletonList(detail));

            var page = service.listByMerchant(2001L, 1, 10);

            assertThat(page.getRecords()).hasSize(1);
            assertThat(page.getRecords().get(0).getBatchNo()).isEqualTo("REC001");
        }

        private void stubMixedMerchantBatches() {
            when(orderClient.listOrderNosByMerchant(2001L))
                    .thenReturn(Result.ok(List.of("ORD-A", "ORD-B", "ORD-C")));
            List<Reconciliation> batches = new ArrayList<>();
            var details = when(detailMapper.selectList(any(LambdaQueryWrapper.class)));
            for (String batchNo : List.of("A", "X", "B", "C")) {
                Reconciliation batch = new Reconciliation();
                batch.setId(4L - batches.size());
                batch.setBatchNo(batchNo);
                batch.setStatus(1);
                batches.add(batch);

                ReconciliationDetail detail = new ReconciliationDetail();
                detail.setReconciliationId(batch.getId());
                detail.setOrderNo("ORD-" + batchNo);
                detail.setRecordType("ORDER");
                detail.setMatchStatus("MATCHED");
                details = details.thenReturn(List.of(detail));
            }
            when(reconciliationMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(batches);
        }

        @Test
        void shouldReturnEmptyMerchantPageWhenOffsetExceedsIntegerRange() {
            stubMixedMerchantBatches();

            var page = service.listByMerchant(2001L, Integer.MAX_VALUE, 2);

            assertThat(page.getCurrent()).isEqualTo(Integer.MAX_VALUE);
            assertThat(page.getSize()).isEqualTo(2);
            assertThat(page.getTotal()).isEqualTo(3);
            assertThat(page.getRecords()).isEmpty();
        }

        @Test
        void shouldPageAfterFilteringOtherMerchantsBatches() {
            stubMixedMerchantBatches();

            var page = service.listByMerchant(2001L, 2, 2);
            verifyBatchOrder();

            assertThat(page.getCurrent()).isEqualTo(2);
            assertThat(page.getSize()).isEqualTo(2);
            assertThat(page.getTotal()).isEqualTo(3);
            assertThat(page.getRecords()).extracting(ReconciliationVO::getBatchNo).containsExactly("C");
        }
    }

    @Nested
    class DetailTests {
        @Test
        void shouldGetReconciliationDetail() {
            Reconciliation r = new Reconciliation();
            r.setId(1L); r.setBatchNo("REC001"); r.setStatus(1);
            r.setMatchedCount(1); r.setUnmatchedCount(0);
            when(reconciliationMapper.selectById(1L)).thenReturn(r);

            ReconciliationDetail d = new ReconciliationDetail();
            d.setId(1L); d.setReconciliationId(1L); d.setRecordType("ORDER");
            d.setOrderNo("ORD001"); d.setAmount(new BigDecimal("100.00")); d.setMatchStatus("MATCHED");
            when(detailMapper.selectList(any(LambdaQueryWrapper.class)))
                    .thenReturn(Collections.singletonList(d));

            ReconciliationVO vo = service.getReconciliationDetail(1L);
            assertThat(vo).isNotNull();
            assertThat(vo.getDetails()).hasSize(1);
            assertThat(vo.getDetails().get(0).getAmount()).isEqualByComparingTo("100.00");
            assertThat(vo.getDetails().get(0).getMatchStatus()).isEqualTo("MATCHED");
        }

        @Test
        void shouldReturnNullWhenReconciliationNotFound() {
            when(reconciliationMapper.selectById(999L)).thenReturn(null);
            assertThat(service.getReconciliationDetail(999L)).isNull();
        }

        @ParameterizedTest
        @EnumSource(OrderScopeFailure.class)
        void shouldRejectReconciliationDetailOnFailedOrderScope(OrderScopeFailure failure) {
            Reconciliation reconciliation = new Reconciliation();
            reconciliation.setId(1L);
            when(reconciliationMapper.selectById(1L)).thenReturn(reconciliation);
            stubOrderScope(failure);

            assertThat(service.getReconciliationDetailByMerchant(2001L, 1L)).isNull();

            var order = inOrder(reconciliationMapper, orderClient);
            order.verify(reconciliationMapper).selectById(1L);
            order.verify(orderClient).listOrderNosByMerchant(2001L);
            verifyNoMoreInteractions(reconciliationMapper, orderClient);
            verifyNoInteractions(detailMapper);
        }

        @Test
        void shouldOnlyReturnMerchantReconciliationDetails() {
            Reconciliation reconciliation = new Reconciliation();
            reconciliation.setId(1L);
            reconciliation.setBatchNo("REC001");
            reconciliation.setStatus(1);
            when(reconciliationMapper.selectById(1L)).thenReturn(reconciliation);
            when(orderClient.listOrderNosByMerchant(2001L)).thenReturn(Result.ok(List.of("ORD001")));

            ReconciliationDetail ownDetail = new ReconciliationDetail();
            ownDetail.setId(1L);
            ownDetail.setReconciliationId(1L);
            ownDetail.setOrderNo("ORD001");
            ownDetail.setRecordType("ORDER");
            ownDetail.setMatchStatus("MATCHED");

            ReconciliationDetail otherDetail = new ReconciliationDetail();
            otherDetail.setId(2L);
            otherDetail.setReconciliationId(1L);
            otherDetail.setOrderNo("ORD999");
            otherDetail.setRecordType("ORDER");
            otherDetail.setMatchStatus("MATCHED");

            when(detailMapper.selectList(any(LambdaQueryWrapper.class)))
                    .thenReturn(List.of(ownDetail, otherDetail));

            ReconciliationVO result = service.getReconciliationDetailByMerchant(2001L, 1L);

            assertThat(result.getDetails()).hasSize(1);
            assertThat(result.getDetails().get(0).getOrderNo()).isEqualTo("ORD001");
        }
    }

    @Nested
    class BoundaryTests {
        @Test
        void shouldHandleLargeDataSet() {
            List<Payment> largePayments = new ArrayList<>();
            for (int i = 0; i < 100; i++) {
                Payment p = new Payment();
                p.setId((long) i); p.setPaymentNo("PAY" + i); p.setOrderNo("ORD" + i);
                p.setAmount(new BigDecimal("10.00")); p.setStatus(1);
                largePayments.add(p);
            }
            List<ReconOrderVO> largeOrders = new ArrayList<>();
            for (int i = 0; i < 100; i++) {
                largeOrders.add(buildOrder("ORD" + i, new BigDecimal("10.00"), 1));
            }
            when(paymentMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(largePayments);
            when(orderClient.getOrdersForRecon(any(), any())).thenReturn(Result.ok(largeOrders));
            when(reconciliationMapper.insert(any(Reconciliation.class))).thenReturn(1);
            when(detailMapper.insert(any(ReconciliationDetail.class))).thenReturn(1);

            ReconciliationVO vo = service.runReconciliation();
            assertThat(vo.getMatchedCount()).isEqualTo(100);
        }

        @Test
        void shouldHandleNullOrderAmount() {
            when(paymentMapper.selectList(any(LambdaQueryWrapper.class)))
                    .thenReturn(Collections.singletonList(payment1));
            List<ReconOrderVO> orders = Collections.singletonList(
                    buildOrder("ORD001", null, 1));
            when(orderClient.getOrdersForRecon(any(), any())).thenReturn(Result.ok(orders));
            when(reconciliationMapper.insert(any(Reconciliation.class))).thenReturn(1);
            when(detailMapper.insert(any(ReconciliationDetail.class))).thenReturn(1);

            assertThatCode(() -> service.runReconciliation()).doesNotThrowAnyException();
        }

        @Test
        void shouldHandlePaymentWithNullOrderNo() {
            payment1.setOrderNo(null);
            when(paymentMapper.selectList(any(LambdaQueryWrapper.class)))
                    .thenReturn(Collections.singletonList(payment1));
            when(orderClient.getOrdersForRecon(any(), any())).thenReturn(Result.ok(Collections.emptyList()));
            when(reconciliationMapper.insert(any(Reconciliation.class))).thenReturn(1);

            assertThatCode(() -> service.runReconciliation()).doesNotThrowAnyException();
        }

        @Test
        void shouldHandlePartialAmountMatch() {
            List<Payment> payments = Arrays.asList(payment1, payment2);
            List<ReconOrderVO> orders = Arrays.asList(
                    buildOrder("ORD001", new BigDecimal("100.00"), 1),
                    buildOrder("ORD002", new BigDecimal("199.99"), 1));
            when(paymentMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(payments);
            when(orderClient.getOrdersForRecon(any(), any())).thenReturn(Result.ok(orders));
            when(reconciliationMapper.insert(any(Reconciliation.class))).thenReturn(1);
            when(detailMapper.insert(any(ReconciliationDetail.class))).thenReturn(1);

            ReconciliationVO vo = service.runReconciliation();
            assertThat(vo.getMatchedCount()).isEqualTo(1);
        }
    }

    private ReconOrderVO buildOrder(String orderNo, BigDecimal amount, Integer status) {
        ReconOrderVO vo = new ReconOrderVO();
        vo.setOrderNo(orderNo);
        vo.setAmount(amount);
        vo.setStatus(status);
        return vo;
    }
}

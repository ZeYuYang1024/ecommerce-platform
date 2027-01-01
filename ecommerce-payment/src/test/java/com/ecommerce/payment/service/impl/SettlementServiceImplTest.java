package com.ecommerce.payment.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ecommerce.payment.dto.response.SettlementVO;
import com.ecommerce.payment.entity.DailySettlement;
import com.ecommerce.payment.entity.Payment;
import com.ecommerce.payment.entity.Refund;
import com.ecommerce.payment.entity.SettlementAdjustment;
import com.ecommerce.payment.mapper.SettlementAdjustmentMapper;
import com.ecommerce.common.result.BusinessException;
import com.ecommerce.common.result.Result;
import com.ecommerce.payment.mapper.DailySettlementMapper;
import com.ecommerce.payment.mapper.PaymentMapper;
import com.ecommerce.payment.mapper.RefundMapper;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SettlementServiceImplTest {

    @Mock private DailySettlementMapper settlementMapper;
    @Mock private PaymentMapper paymentMapper;
    @Mock private RefundMapper refundMapper;
    @Mock private SettlementAdjustmentMapper adjustmentMapper;
    @Mock private com.ecommerce.payment.client.OrderClient orderClient;
    @InjectMocks private SettlementServiceImpl service;

    private void stubNewSettlement(LocalDate date) {
        DailySettlement draft = new DailySettlement();
        draft.setId(1L);
        draft.setSettlementDate(date);
        draft.setStatus(0);
        when(settlementMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(draft);
    }

    @Nested
    class GenerateSettlementTests {
        @Test
        void shouldGenerateSettlementForYesterday() {
            stubNewSettlement(LocalDate.now().minusDays(1));

            Payment payment = buildPayment(1L, new BigDecimal("500.00"), 1, LocalDateTime.now().minusDays(1));
            when(paymentMapper.selectList(any(LambdaQueryWrapper.class)))
                    .thenReturn(Collections.singletonList(payment));

            Refund refund = buildRefund(1L, new BigDecimal("100.00"), 1, LocalDateTime.now().minusDays(1));
            when(refundMapper.selectList(any(LambdaQueryWrapper.class)))
                    .thenReturn(Collections.singletonList(refund));

            when(settlementMapper.updateById(any(DailySettlement.class))).thenReturn(1);

            SettlementVO vo = service.generateSettlement(null);
            assertThat(vo.getTotalPaymentCount()).isEqualTo(1);
            assertThat(vo.getTotalPaymentAmount()).isEqualByComparingTo("500.00");
            assertThat(vo.getTotalRefundCount()).isEqualTo(1);
            assertThat(vo.getNetAmount()).isEqualByComparingTo("400.00");
            assertThat(vo.getStatus()).isEqualTo(1);
        }

        @Test
        void closedSettlementAppendsAdjustmentWithoutChangingTheOriginalSnapshot() {
            DailySettlement existing = new DailySettlement();
            existing.setId(1L);
            existing.setSettlementDate(LocalDate.now().minusDays(1));
            existing.setTotalPaymentCount(1);
            existing.setTotalPaymentAmount(new BigDecimal("300.00"));
            existing.setTotalRefundCount(0);
            existing.setTotalRefundAmount(BigDecimal.ZERO);
            existing.setNetAmount(new BigDecimal("300.00"));
            existing.setStatus(1);
            when(settlementMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(existing);
            when(paymentMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(
                    buildPayment(1L, new BigDecimal("300.00"), 1, LocalDateTime.now().minusDays(1))));
            when(refundMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(
                    buildRefund(1L, new BigDecimal("40.00"), 1, LocalDateTime.now().minusDays(1))));

            SettlementVO vo = service.generateSettlement(null);

            assertThat(vo.getBaseNetAmount()).isEqualByComparingTo("300.00");
            assertThat(vo.getNetAmount()).isEqualByComparingTo("260.00");
            assertThat(vo.getAdjustmentCount()).isEqualTo(1);
            verify(adjustmentMapper).insert(any(SettlementAdjustment.class));
            verify(settlementMapper, never()).updateById(any(DailySettlement.class));
        }

        @Test
        void rejectsAnOpenSettlementDate() {
            assertThatThrownBy(() -> service.generateSettlement(LocalDate.now().toString()))
                    .isInstanceOf(BusinessException.class);
            verify(settlementMapper, never()).ensureDay(any(), any());
        }

        @Test
        void shouldHandleDateParam() {
            String dateStr = "2026-05-01";
            stubNewSettlement(LocalDate.parse(dateStr));
            when(paymentMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(Collections.emptyList());
            when(refundMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(Collections.emptyList());
            when(settlementMapper.updateById(any(DailySettlement.class))).thenReturn(1);

            SettlementVO vo = service.generateSettlement(dateStr);
            assertThat(vo.getSettlementDate().toString()).isEqualTo(dateStr);
        }
    }

    @Nested
    class ListTests {
        @Test
        void shouldListSettlements() {
            DailySettlement settlement = new DailySettlement();
            settlement.setId(1L);
            settlement.setSettlementDate(LocalDate.now().minusDays(1));
            settlement.setTotalPaymentAmount(new BigDecimal("500.00"));
            settlement.setNetAmount(new BigDecimal("400.00"));
            settlement.setStatus(1);

            when(settlementMapper.selectPage(any(Page.class), any(LambdaQueryWrapper.class)))
                    .thenAnswer(invocation -> {
                        Page<DailySettlement> page = invocation.getArgument(0);
                        page.setRecords(Collections.singletonList(settlement));
                        page.setTotal(1);
                        return page;
                    });

            Page<SettlementVO> result = service.listSettlements(1, 10);
            assertThat(result.getRecords()).hasSize(1);
            assertThat(result.getRecords().get(0).getStatus()).isEqualTo(1);
        }

        @Test
        void shouldReturnEmptyList() {
            when(settlementMapper.selectPage(any(Page.class), any(LambdaQueryWrapper.class)))
                    .thenAnswer(invocation -> {
                        Page<DailySettlement> page = invocation.getArgument(0);
                        page.setRecords(Collections.emptyList());
                        page.setTotal(0);
                        return page;
                    });

            assertThat(service.listSettlements(1, 10).getRecords()).isEmpty();
        }

        @Test
        void shouldRejectSettlementListOnFailedOrderScope() {
            Result<List<String>> failure = Result.fail(500, "order lookup failed");
            failure.setData(List.of("ORD001"));
            when(orderClient.listOrderNosByMerchant(2001L)).thenReturn(failure);

            var page = service.listByMerchant(2001L, 3, 17);

            verify(orderClient).listOrderNosByMerchant(2001L);
            verifyNoInteractions(paymentMapper, refundMapper);
            assertThat(page.getCurrent()).isEqualTo(3);
            assertThat(page.getSize()).isEqualTo(17);
            assertThat(page.getTotal()).isZero();
            assertThat(page.getRecords()).isEmpty();
        }

        @Test
        void shouldListSettlementsByMerchant() {
            when(orderClient.listOrderNosByMerchant(2001L))
                    .thenReturn(Result.ok(List.of("ORD001")));

            Payment payment = buildPayment(1L, new BigDecimal("500.00"), 1, LocalDateTime.of(2026, 5, 15, 10, 0));
            payment.setOrderNo("ORD001");
            when(paymentMapper.selectList(any(LambdaQueryWrapper.class)))
                    .thenReturn(Collections.singletonList(payment));

            Refund refund = buildRefund(1L, new BigDecimal("100.00"), 1, LocalDateTime.of(2026, 5, 15, 12, 0));
            refund.setOrderNo("ORD001");
            when(refundMapper.selectList(any(LambdaQueryWrapper.class)))
                    .thenReturn(Collections.singletonList(refund));

            Page<SettlementVO> result = service.listByMerchant(2001L, 1, 10);

            assertThat(result.getRecords()).hasSize(1);
            assertThat(result.getRecords().get(0).getSettlementDate()).isEqualTo(LocalDate.of(2026, 5, 15));
            assertThat(result.getRecords().get(0).getNetAmount()).isEqualByComparingTo("400.00");
        }

        @Test
        void shouldPageMerchantSettlementsAfterGroupingByDate() {
            LocalDate latest = LocalDate.now().minusDays(1);
            when(orderClient.listOrderNosByMerchant(2001L))
                    .thenReturn(com.ecommerce.common.result.Result.ok(List.of("ORD001", "ORD002", "ORD003", "ORD004")));
            Payment middle = buildPayment(1L, new BigDecimal("30"), 1, latest.minusDays(1).atStartOfDay());
            Payment first = buildPayment(2L, new BigDecimal("50"), 1, latest.atTime(9, 0));
            Payment oldest = buildPayment(3L, new BigDecimal("20"), 1, latest.minusDays(2).atStartOfDay());
            Payment second = buildPayment(4L, new BigDecimal("40"), 1, latest.atTime(10, 0));
            middle.setOrderNo("ORD001");
            first.setOrderNo("ORD002");
            oldest.setOrderNo("ORD003");
            second.setOrderNo("ORD004");
            when(paymentMapper.selectList(any(LambdaQueryWrapper.class)))
                    .thenReturn(List.of(middle, first, oldest, second));
            Refund refund = buildRefund(1L, new BigDecimal("10"), 1, latest.atTime(12, 0));
            refund.setOrderNo("ORD002");
            when(refundMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(refund));

            Page<SettlementVO> page = merchantPage(1, 2, 3);
            assertThat(page.getRecords()).extracting(SettlementVO::getSettlementDate)
                    .containsExactly(latest, latest.minusDays(1));
            SettlementVO daily = page.getRecords().get(0);
            assertThat(daily.getTotalPaymentCount()).isEqualTo(2);
            assertThat(daily.getTotalRefundCount()).isEqualTo(1);
            assertThat(daily.getNetAmount()).isEqualByComparingTo("80");
            assertThat(merchantPage(2, 2, 3).getRecords()).extracting(SettlementVO::getSettlementDate)
                    .containsExactly(latest.minusDays(2));
            assertThat(merchantPage(3, 2, 3).getRecords()).isEmpty();
            assertThat(merchantPage(2, 3, 3).getRecords()).isEmpty();
            assertThat(merchantPage(Integer.MAX_VALUE, 2, 3).getRecords()).isEmpty();
        }

        @Test
        void shouldReturnEmptyPageWithoutMerchantTransactions() {
            when(orderClient.listOrderNosByMerchant(2001L))
                    .thenReturn(com.ecommerce.common.result.Result.ok(List.of("ORD001")));
            when(paymentMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of());
            when(refundMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of());

            assertThat(merchantPage(1, 2, 0).getRecords()).isEmpty();
        }

        private Page<SettlementVO> merchantPage(int page, int size, int expectedTotal) {
            Page<SettlementVO> result = service.listByMerchant(2001L, page, size);
            assertThat(result.getCurrent()).isEqualTo(page);
            assertThat(result.getSize()).isEqualTo(size);
            assertThat(result.getTotal()).isEqualTo(expectedTotal);
            return result;
        }

        @Test
        void shouldUseReadableStatusTextForPlatformSettlements() {
            DailySettlement settlement = new DailySettlement();
            settlement.setId(1L);
            settlement.setSettlementDate(LocalDate.of(2026, 5, 15));
            settlement.setStatus(1);

            when(settlementMapper.selectPage(any(Page.class), any(LambdaQueryWrapper.class)))
                    .thenAnswer(invocation -> {
                        Page<DailySettlement> page = invocation.getArgument(0);
                        page.setRecords(Collections.singletonList(settlement));
                        page.setTotal(1);
                        return page;
                    });

            Page<SettlementVO> result = service.listSettlements(1, 10);

            assertThat(result.getRecords()).hasSize(1);
            assertThat(result.getRecords().get(0).getStatusText()).isEqualTo("已确认");
        }

        @Test
        void shouldUseReadableStatusTextForMerchantSettlements() {
            when(orderClient.listOrderNosByMerchant(2001L))
                    .thenReturn(Result.ok(List.of("ORD001")));

            Payment payment = buildPayment(1L, new BigDecimal("500.00"), 1, LocalDateTime.of(2026, 5, 15, 10, 0));
            payment.setOrderNo("ORD001");
            when(paymentMapper.selectList(any(LambdaQueryWrapper.class)))
                    .thenReturn(Collections.singletonList(payment));

            when(refundMapper.selectList(any(LambdaQueryWrapper.class)))
                    .thenReturn(Collections.emptyList());

            Page<SettlementVO> result = service.listByMerchant(2001L, 1, 10);

            assertThat(result.getRecords()).hasSize(1);
            assertThat(result.getRecords().get(0).getStatusText()).isEqualTo("已确认");
        }
    }

    @Nested
    class BoundaryTests {
        @Test
        void shouldHandleNoPaymentsNoRefunds() {
            stubNewSettlement(LocalDate.now().minusDays(1));
            when(paymentMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(Collections.emptyList());
            when(refundMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(Collections.emptyList());
            when(settlementMapper.updateById(any(DailySettlement.class))).thenReturn(1);

            SettlementVO vo = service.generateSettlement("2026-05-09");
            assertThat(vo.getTotalPaymentCount()).isEqualTo(0);
            assertThat(vo.getNetAmount()).isEqualByComparingTo("0.00");
        }

        @Test
        void shouldOnlyCountPaidPayments() {
            stubNewSettlement(LocalDate.now().minusDays(1));
            Payment paid = buildPayment(1L, new BigDecimal("100.00"), 1, LocalDateTime.now().minusDays(1));
            when(paymentMapper.selectList(any(LambdaQueryWrapper.class)))
                    .thenReturn(Collections.singletonList(paid));
            when(refundMapper.selectList(any(LambdaQueryWrapper.class)))
                    .thenReturn(Collections.emptyList());
            when(settlementMapper.updateById(any(DailySettlement.class))).thenReturn(1);

            SettlementVO vo = service.generateSettlement(null);
            assertThat(vo.getTotalPaymentCount()).isEqualTo(1);
            assertThat(vo.getTotalPaymentAmount()).isEqualByComparingTo("100.00");
        }

        @Test
        void shouldOnlyCountRefundedRefunds() {
            stubNewSettlement(LocalDate.now().minusDays(1));
            when(paymentMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(Collections.emptyList());
            Refund done = buildRefund(1L, new BigDecimal("50.00"), 1, LocalDateTime.now().minusDays(1));
            when(refundMapper.selectList(any(LambdaQueryWrapper.class)))
                    .thenReturn(Collections.singletonList(done));
            when(settlementMapper.updateById(any(DailySettlement.class))).thenReturn(1);

            SettlementVO vo = service.generateSettlement(null);
            assertThat(vo.getTotalRefundCount()).isEqualTo(1);
        }

        @Test
        void shouldHandleLargeAmounts() {
            stubNewSettlement(LocalDate.now().minusDays(1));
            Payment payment = buildPayment(1L, new BigDecimal("99999999.99"), 1, LocalDateTime.now().minusDays(1));
            when(paymentMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(Collections.singletonList(payment));
            when(refundMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(Collections.emptyList());
            when(settlementMapper.updateById(any(DailySettlement.class))).thenReturn(1);

            SettlementVO vo = service.generateSettlement(null);
            assertThat(vo.getTotalPaymentAmount()).isEqualByComparingTo("99999999.99");
        }

        @Test
        void shouldHandleNegativeNetAmount() {
            stubNewSettlement(LocalDate.now().minusDays(1));
            Payment payment = buildPayment(1L, new BigDecimal("50.00"), 1, LocalDateTime.now().minusDays(1));
            when(paymentMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(Collections.singletonList(payment));
            Refund refund = buildRefund(1L, new BigDecimal("100.00"), 1, LocalDateTime.now().minusDays(1));
            when(refundMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(Collections.singletonList(refund));
            when(settlementMapper.updateById(any(DailySettlement.class))).thenReturn(1);

            SettlementVO vo = service.generateSettlement(null);
            assertThat(vo.getNetAmount()).isEqualByComparingTo("-50.00");
        }

        @Test
        void shouldFilterByDateOnlyFromYesterday() {
            stubNewSettlement(LocalDate.now().minusDays(1));
            Payment yesterday = buildPayment(2L, new BigDecimal("200.00"), 1, LocalDateTime.now().minusDays(1));
            when(paymentMapper.selectList(any(LambdaQueryWrapper.class)))
                    .thenReturn(Collections.singletonList(yesterday));
            when(refundMapper.selectList(any(LambdaQueryWrapper.class)))
                    .thenReturn(Collections.emptyList());
            when(settlementMapper.updateById(any(DailySettlement.class))).thenReturn(1);

            SettlementVO vo = service.generateSettlement(null);
            assertThat(vo.getTotalPaymentCount()).isEqualTo(1);
            assertThat(vo.getTotalPaymentAmount()).isEqualByComparingTo("200.00");
        }
    }

    private Payment buildPayment(Long id, BigDecimal amount, int status, LocalDateTime createdAt) {
        Payment payment = new Payment();
        payment.setId(id);
        payment.setAmount(amount);
        payment.setStatus(status);
        payment.setCreatedAt(createdAt);
        return payment;
    }

    private Refund buildRefund(Long id, BigDecimal amount, int status, LocalDateTime createdAt) {
        Refund refund = new Refund();
        refund.setId(id);
        refund.setAmount(amount);
        refund.setStatus(status);
        refund.setCreatedAt(createdAt);
        return refund;
    }
}

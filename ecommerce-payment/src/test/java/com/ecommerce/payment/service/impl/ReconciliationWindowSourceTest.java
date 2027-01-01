package com.ecommerce.payment.service.impl;

import com.ecommerce.common.constant.OrderStatus;
import com.ecommerce.common.dto.ReconOrderVO;
import com.ecommerce.common.result.Result;
import com.ecommerce.payment.client.OrderClient;
import com.ecommerce.payment.dto.response.ReconciliationVO;
import com.ecommerce.payment.entity.Payment;
import com.ecommerce.payment.entity.Reconciliation;
import com.ecommerce.payment.entity.ReconciliationDetail;
import com.ecommerce.payment.mapper.PaymentMapper;
import com.ecommerce.payment.mapper.ReconciliationDetailMapper;
import com.ecommerce.payment.mapper.ReconciliationMapper;
import com.ecommerce.payment.mapper.RefundMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ReconciliationWindowSourceTest {

    @Mock private ReconciliationMapper reconciliationMapper;
    @Mock private ReconciliationDetailMapper detailMapper;
    @Mock private PaymentMapper paymentMapper;
    @Mock private RefundMapper refundMapper;
    @Mock private OrderClient orderClient;
    @InjectMocks private ReconciliationServiceImpl service;

    private static Stream<ReconOrderVO> invalidRows() {
        return Stream.of(null, order(null, 1), order("", 1), order(" \t ", 1), order("\u3000", 1));
    }

    @ParameterizedTest
    @MethodSource("invalidRows")
    void rejectsEntireWindowBeforeReadingPaymentsOrRefunds(ReconOrderVO invalid) {
        window(order("ORD1", 10), invalid);

        ReconciliationVO result = service.runReconciliation();

        assertEmptyBatch(result, 2, "订单数据读取失败，请重跑对账");
        verifyNoInteractions(paymentMapper, refundMapper, detailMapper);
        verify(orderClient, never()).getOrdersByNumberForRecon(any());
    }

    @Test
    void propagatesFailedBatchInsertWithoutRetry() {
        window(order("ORD1", 10), order(" ", 1));
        var failure = new IllegalStateException("insert failed");
        when(reconciliationMapper.insert(any(Reconciliation.class))).thenThrow(failure);

        assertThatThrownBy(service::runReconciliation).isSameAs(failure);

        assertThat(insertedBatch().getStatus()).isEqualTo(2);
        verifyNoInteractions(paymentMapper, refundMapper, detailMapper);
        verify(orderClient, never()).getOrdersByNumberForRecon(any());
    }

    @Test
    void completesEmptyWindowWithoutTransactions() {
        window();

        assertEmptyBatch(service.runReconciliation(), 1, null);
        verifyNoInteractions(detailMapper);
        verify(orderClient, never()).getOrdersByNumberForRecon(any());
    }

    @Test
    void looksUpMissingOrderForPaymentInEmptyWindow() {
        window();
        payment("ORD1");
        when(orderClient.getOrdersByNumberForRecon(List.of("ORD1")))
                .thenReturn(Result.ok(List.of(order("ORD1", 10))));

        assertMatched(service.runReconciliation(), "ORD1");
        verify(orderClient).getOrdersByNumberForRecon(List.of("ORD1"));
    }

    @Test
    void keepsFirstAmountAndOriginalNumberForDuplicateOrders() {
        String number = " ORD1 ";
        window(order(number, 10), order(number, 20));
        payment(number);

        assertMatched(service.runReconciliation(), number);
        verify(orderClient, never()).getOrdersByNumberForRecon(any());
    }

    private void assertMatched(ReconciliationVO result, String number) {
        assertThat(result.getStatus()).isEqualTo(1);
        assertThat(result.getTotalOrderCount()).isOne();
        assertThat(result.getTotalPaymentCount()).isOne();
        assertThat(result.getMatchedCount()).isOne();
        assertThat(result.getUnmatchedCount()).isZero();
        var detail = ArgumentCaptor.forClass(ReconciliationDetail.class);
        verify(detailMapper).insert(detail.capture());
        assertThat(detail.getValue().getOrderNo()).isEqualTo(number);
        assertThat(detail.getValue().getAmount()).isEqualByComparingTo(BigDecimal.TEN);
    }

    private void assertEmptyBatch(ReconciliationVO result, int status, String reason) {
        for (Object batch : List.of(result, insertedBatch())) {
            assertThat(batch).extracting("status", "failureReason", "totalOrderCount", "totalPaymentCount",
                    "matchedCount", "unmatchedCount", "processingCount")
                    .containsExactly(status, reason, 0, 0, 0, 0, 0);
        }
    }

    private Reconciliation insertedBatch() {
        var batch = ArgumentCaptor.forClass(Reconciliation.class);
        verify(reconciliationMapper).insert(batch.capture());
        return batch.getValue();
    }

    private void window(ReconOrderVO... orders) {
        when(orderClient.getOrdersForRecon(any(), any())).thenReturn(Result.ok(Arrays.asList(orders)));
    }

    private void payment(String number) {
        Payment payment = new Payment();
        payment.setOrderNo(number);
        payment.setAmount(BigDecimal.TEN);
        payment.setStatus(1);
        when(paymentMapper.selectList(any())).thenReturn(List.of(payment));
    }

    private static ReconOrderVO order(String number, int amount) {
        ReconOrderVO order = new ReconOrderVO();
        order.setOrderNo(number);
        order.setAmount(BigDecimal.valueOf(amount));
        order.setStatus(OrderStatus.PAID);
        return order;
    }
}

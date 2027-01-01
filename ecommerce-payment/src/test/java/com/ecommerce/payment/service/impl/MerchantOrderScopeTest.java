package com.ecommerce.payment.service.impl;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ecommerce.common.result.Result;
import com.ecommerce.payment.client.OrderClient;
import com.ecommerce.payment.entity.Reconciliation;
import com.ecommerce.payment.mapper.PaymentMapper;
import com.ecommerce.payment.mapper.ReconciliationDetailMapper;
import com.ecommerce.payment.mapper.ReconciliationMapper;
import com.ecommerce.payment.mapper.RefundMapper;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class MerchantOrderScopeTest {
    @Mock private OrderClient orderClient;
    @Mock private PaymentMapper paymentMapper;
    @Mock private RefundMapper refundMapper;
    @Mock private ReconciliationMapper reconciliationMapper;
    @Mock private ReconciliationDetailMapper detailMapper;
    @InjectMocks private PaymentServiceImpl payments;
    @InjectMocks private SettlementServiceImpl settlements;
    @InjectMocks private ReconciliationServiceImpl reconciliations;

    enum ScopeResponse { ERROR_WITH_DATA, NULL_RESPONSE, NULL_DATA, EMPTY_LIST, EXCEPTION }

    private void stubScope(ScopeResponse response) {
        var stub = when(orderClient.listOrderNosByMerchant(2001L));
        switch (response) {
            case ERROR_WITH_DATA -> {
                var result = Result.ok(List.of("ORD001", "202605091200000001"));
                result.setCode(403);
                stub.thenReturn(result);
            }
            case NULL_RESPONSE -> stub.thenReturn((Result<List<String>>) null);
            case NULL_DATA -> stub.thenReturn(Result.ok());
            case EMPTY_LIST -> stub.thenReturn(Result.ok(List.of()));
            case EXCEPTION -> stub.thenThrow(new IllegalStateException("order service unavailable"));
        }
    }

    private void assertEmptyPage(Page<?> page) {
        assertThat(page.getCurrent()).isEqualTo(3);
        assertThat(page.getSize()).isEqualTo(17);
        assertThat(page.getTotal()).isZero();
        assertThat(page.getRecords()).isEmpty();
    }

    @ParameterizedTest
    @EnumSource
    void deniesPaymentList(ScopeResponse response) {
        stubScope(response);
        var page = payments.listByMerchant(2001L, null, 3, 17);
        verifyNoInteractions(paymentMapper);
        assertEmptyPage(page);
    }

    @ParameterizedTest
    @EnumSource
    void deniesSettlementList(ScopeResponse response) {
        stubScope(response);
        var page = settlements.listByMerchant(2001L, 3, 17);
        verifyNoInteractions(paymentMapper, refundMapper);
        assertEmptyPage(page);
    }

    @ParameterizedTest
    @EnumSource
    void deniesReconciliationList(ScopeResponse response) {
        stubScope(response);
        var page = reconciliations.listByMerchant(2001L, 3, 17);
        verifyNoInteractions(reconciliationMapper, detailMapper);
        assertEmptyPage(page);
    }

    @ParameterizedTest
    @EnumSource
    void deniesReconciliationDetail(ScopeResponse response) {
        var batch = new Reconciliation();
        batch.setId(1L);
        when(reconciliationMapper.selectById(1L)).thenReturn(batch);
        stubScope(response);
        var detail = reconciliations.getReconciliationDetailByMerchant(2001L, 1L);
        verify(reconciliationMapper).selectById(1L);
        verifyNoInteractions(detailMapper);
        assertThat(detail).isNull();
    }
}

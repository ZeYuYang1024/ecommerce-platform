package com.ecommerce.member.service.impl;

import com.ecommerce.common.dto.OrderMemberVO;
import com.ecommerce.member.client.OrderClient;
import com.ecommerce.member.mapper.GrowthTransactionMapper;
import com.ecommerce.member.mapper.MemberOrderFinanceMapper;
import com.ecommerce.member.entity.GrowthTransaction;
import com.ecommerce.member.entity.PointsTransaction;
import com.ecommerce.member.mapper.PointsReservationMapper;
import com.ecommerce.member.mapper.PointsTransactionMapper;
import com.ecommerce.member.service.GrowthService;
import com.ecommerce.member.service.PointsService;
import com.ecommerce.member.service.PointsReservationService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PendingPartialRefundTest {

    @Mock private MemberOrderFinanceMapper finance;
    @Mock private PointsReservationMapper reservationMapper;
    @Mock private PointsTransactionMapper pointsMapper;
    @Mock private GrowthTransactionMapper growthMapper;
    @Mock private PointsReservationService reservations;
    @Mock private PointsService pointsService;
    @Mock private GrowthService growthService;
    @Mock private OrderClient orderClient;

    @InjectMocks private RefundCompensationServiceImpl service;

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"0", "-1"})
    void missingOrNonPositiveRefundSkipsFullRefundCheckAndBenefits(BigDecimal cumulative) {
        when(finance.partialRefundAmount("O1")).thenReturn(cumulative);

        service.settlePendingPartialRefund(order());

        InOrder calls = inOrder(finance);
        calls.verify(finance).lockOrder("O1");
        calls.verify(finance).partialRefundAmount("O1");
        verifyNoMoreInteractions(finance);
        verifyNoBenefits();
    }

    @Test
    void fullyRefundedOrderSkipsBenefitsDespitePositivePartialRefund() {
        when(finance.partialRefundAmount("O1")).thenReturn(BigDecimal.valueOf(25));
        when(finance.isFullyRefunded("O1")).thenReturn(true);

        service.settlePendingPartialRefund(order());

        InOrder calls = inOrder(finance);
        calls.verify(finance).lockOrder("O1");
        calls.verify(finance).partialRefundAmount("O1");
        calls.verify(finance).isFullyRefunded("O1");
        verifyNoMoreInteractions(finance);
        verifyNoBenefits();
    }

    @Test
    void withoutReservationReversesCumulativeRewardAndOnlyOutstandingGrowth() {
        when(finance.partialRefundAmount("O1")).thenReturn(BigDecimal.valueOf(25));
        when(finance.isFullyRefunded("O1")).thenReturn(false);
        when(reservationMapper.selectOne(any())).thenReturn(null);
        PointsTransaction reward = new PointsTransaction();
        reward.setAmount(103);
        when(pointsMapper.selectOne(any())).thenReturn(reward);
        GrowthTransaction earned = new GrowthTransaction();
        earned.setAmount(83);
        GrowthTransaction reversed = new GrowthTransaction();
        reversed.setAmount(-6);
        when(growthMapper.selectOne(any())).thenReturn(earned);
        when(growthMapper.selectList(any())).thenReturn(List.of(reversed));

        service.settlePendingPartialRefund(order());

        InOrder calls = inOrder(finance, reservationMapper, pointsMapper, pointsService, growthMapper, growthService);
        calls.verify(finance).lockOrder("O1");
        calls.verify(finance).partialRefundAmount("O1");
        calls.verify(finance).isFullyRefunded("O1");
        calls.verify(reservationMapper).selectOne(any());
        calls.verify(pointsMapper).selectOne(any());
        calls.verify(pointsService).reverseEarn(reward, "O1", 25, "ORDER:O1:EARN_REVERSED:25");
        calls.verify(growthMapper).selectOne(any());
        calls.verify(growthMapper).selectList(any());
        calls.verify(growthService).add(7L, -14, "ORDER_REFUND", "O1",
                "ORDER:O1:GROWTH_REVERSED:20", "退款扣回成长值");
        verifyNoMoreInteractions(finance, reservationMapper, pointsMapper, pointsService, growthMapper, growthService);
        verifyNoInteractions(reservations, orderClient);
    }

    private void verifyNoBenefits() {
        verifyNoInteractions(reservationMapper, pointsMapper, growthMapper, reservations,
                pointsService, growthService, orderClient);
    }

    private OrderMemberVO order() {
        OrderMemberVO order = new OrderMemberVO();
        order.setOrderNo("O1");
        order.setUserId(7L);
        order.setTotalAmount(BigDecimal.valueOf(100));
        return order;
    }
}

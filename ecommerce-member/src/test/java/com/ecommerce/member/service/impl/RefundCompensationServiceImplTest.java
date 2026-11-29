package com.ecommerce.member.service.impl;

import com.ecommerce.common.dto.OrderMemberVO;
import com.ecommerce.common.result.Result;
import com.ecommerce.member.client.OrderClient;
import com.ecommerce.member.dto.request.internal.RefundCompensationRequest;
import com.ecommerce.member.dto.response.internal.RefundCompensationResult;
import com.ecommerce.member.entity.PointsReservation;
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
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RefundCompensationServiceImplTest {

    @Mock
    private PointsReservationMapper pointsReservationMapper;

    @Mock
    private MemberOrderFinanceMapper finance;

    @Mock
    private PointsTransactionMapper pointsTransactionMapper;

    @Mock
    private GrowthTransactionMapper growthTransactionMapper;

    @Mock
    private PointsReservationService reservations;

    @Mock
    private PointsService pointsService;

    @Mock
    private GrowthService growthService;

    @Mock
    private OrderClient orderClient;

    @InjectMocks
    private RefundCompensationServiceImpl service;

    @Test
    void compensateShouldReverseFullRefundExactlyOnce() {
        mockOrder("ORD-1", 10001L, "199.00");
        PointsReservation reservation = new PointsReservation();
        reservation.setId(10L);
        reservation.setReservationNo("PR1");
        reservation.setOrderNo("ORD-1");
        reservation.setUserId(10001L);
        reservation.setReservedPoints(120);
        reservation.setConsumedPoints(120);
        reservation.setStatus("CONSUMED");
        when(pointsReservationMapper.selectOne(any())).thenReturn(reservation);
        when(pointsReservationMapper.updateById(org.mockito.ArgumentMatchers.<PointsReservation>any())).thenReturn(1);

        RefundCompensationResult result = service.compensate(new RefundCompensationRequest(
                "RF1", "ORD-1", 10001L, new BigDecimal("199.00"), "FULL", "refund:ORD-1:RF1"));

        assertThat(result.getRestoredPoints()).isEqualTo(120);
        verify(pointsService).reverseSpend(10001L, 120, "REFUND", "ORD-1",
                "ORDER:ORD-1:RESTORE_POINTS:120", "退款退回积分", "PR1", null);
        verify(finance).markFullyRefunded("ORD-1");
    }

    @Test
    void compensateShouldBeIdempotentByRefundRequestKey() {
        when(finance.isFullyRefunded("ORD-1")).thenReturn(true);

        RefundCompensationResult result = service.compensate(new RefundCompensationRequest(
                "RF1", "ORD-1", 10001L, new BigDecimal("199.00"), "FULL", "refund:ORD-1:RF1"));

        assertThat(result.isDuplicate()).isTrue();
        verify(pointsService, never()).reverseSpend(any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void fullRefundShouldReverseOriginalBenefitsWithoutAnyReservation() {
        mockOrder("ORD-1", 10001L, "100.00");
        PointsTransaction reward = new PointsTransaction();
        reward.setAmount(150);
        when(pointsTransactionMapper.selectOne(any())).thenReturn(reward);
        GrowthTransaction earned = new GrowthTransaction();
        earned.setAmount(100);
        when(growthTransactionMapper.selectOne(any())).thenReturn(earned);

        var result = service.compensate(new RefundCompensationRequest(
                "RF2", "ORD-1", 10001L, new BigDecimal("100.00"), "FULL", "refund:ORD-1:RF2"));

        assertThat(result.getReversedGrowth()).isEqualTo(100);
        verify(pointsService).reverseEarn(reward, "ORD-1", 150, "ORDER:ORD-1:EARN_REVERSED:150");
        verify(growthService).add(10001L, -100, "ORDER_REFUND", "ORD-1",
                "ORDER:ORD-1:GROWTH_REVERSED:100", "退款扣回成长值");
    }

    @Test
    void fullRefundShouldRejectOrderOwnedByAnotherUser() {
        mockOrder("ORD-1", 20002L, "100.00");

        RefundCompensationResult result = service.compensate(new RefundCompensationRequest(
                "RF3", "ORD-1", 10001L, new BigDecimal("100.00"), "FULL", "refund:ORD-1:RF3"));

        assertThat(result.isDuplicate()).isFalse();
        verify(pointsReservationMapper, never()).selectOne(any());
        verify(pointsService, never()).reverseSpend(any(), any(), any(), any(), any(), any(), any(), any());
        verify(pointsService, never()).reverseEarn(any(), anyString(), anyInt(), anyString());
        verify(growthService, never()).add(anyLong(), anyInt(), anyString(), anyString(), anyString(), anyString());
        verify(finance, never()).markFullyRefunded("ORD-1");
    }

    @Test
    void fullRefundShouldRejectCumulativeAmountBelowOrderTotal() {
        mockOrder("ORD-1", 10001L, "100.00");

        RefundCompensationResult result = service.compensate(new RefundCompensationRequest(
                "RF4", "ORD-1", 10001L, new BigDecimal("40.00"), "FULL", "refund:ORD-1:RF4",
                new BigDecimal("90.00")));

        assertThat(result.isDuplicate()).isFalse();
        verify(pointsReservationMapper, never()).selectOne(any());
        verify(pointsService, never()).reverseSpend(any(), any(), any(), any(), any(), any(), any(), any());
        verify(pointsService, never()).reverseEarn(any(), anyString(), anyInt(), anyString());
        verify(growthService, never()).add(anyLong(), anyInt(), anyString(), anyString(), anyString(), anyString());
        verify(finance, never()).markFullyRefunded("ORD-1");
    }

    @Test
    void partialRefundUsesCumulativeCashAndReturnsOnlyTheDifference() {
        PointsReservation reservation = new PointsReservation();
        reservation.setId(10L);
        reservation.setReservationNo("PR1");
        reservation.setOrderNo("ORD-1");
        reservation.setUserId(10001L);
        reservation.setReservedPoints(5000);
        reservation.setConsumedPoints(5000);
        reservation.setStatus("CONSUMED");
        when(pointsReservationMapper.selectOne(any())).thenReturn(reservation);
        when(pointsReservationMapper.updateById(org.mockito.ArgumentMatchers.<PointsReservation>any())).thenReturn(1);
        OrderMemberVO order = new OrderMemberVO();
        order.setOrderNo("ORD-1");
        order.setUserId(10001L);
        order.setOriginalAmount(new BigDecimal("199.00"));
        order.setTotalAmount(new BigDecimal("149.00"));
        order.setPointsUsed(5000);
        order.setPointsDeductionAmount(new BigDecimal("50.00"));
        order.setPointsDeductionRatio(100);
        when(orderClient.getOrderForMember("ORD-1")).thenReturn(Result.ok(order));

        PointsTransaction previous = new PointsTransaction();
        previous.setAmount(671);
        previous.setSourceId("ORD-1");
        when(pointsTransactionMapper.selectList(any())).thenReturn(java.util.List.of(previous));
        when(finance.partialRefundAmount("ORD-1")).thenReturn(new BigDecimal("20.00"));

        RefundCompensationResult result = service.compensate(new RefundCompensationRequest(
                "RF2", "ORD-1", 10001L, new BigDecimal("30.00"), "PARTIAL", "refund:ORD-1:RF2", new BigDecimal("50.00")));

        assertThat(result.getRestoredPoints()).isEqualTo(1006);
        verify(pointsService).reverseSpend(10001L, 1006, "REFUND", "ORD-1",
                "ORDER:ORD-1:RESTORE_POINTS:1677", "退款退回积分", "PR1", null);
    }

    private void mockOrder(String orderNo, Long userId, String totalAmount) {
        OrderMemberVO order = new OrderMemberVO();
        order.setOrderNo(orderNo);
        order.setUserId(userId);
        order.setTotalAmount(new BigDecimal(totalAmount));
        when(orderClient.getOrderForMember(orderNo)).thenReturn(Result.ok(order));
    }
}

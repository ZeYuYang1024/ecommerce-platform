package com.ecommerce.member.service;

import com.ecommerce.common.dto.OrderMemberVO;
import com.ecommerce.member.dto.request.internal.PointsReservationConfirmRequest;
import com.ecommerce.member.entity.PointsReservation;
import com.ecommerce.member.mapper.MemberOrderFinanceMapper;
import com.ecommerce.member.mapper.PointsReservationMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;

class MemberOrderPaymentServiceTest {
    private static final String ORDER_NO = "O-123";
    private final MemberOrderFinanceMapper finance = mock(MemberOrderFinanceMapper.class);
    private final PointsReservationMapper reservations = mock(PointsReservationMapper.class);
    private final PointsReservationService reservationService = mock(PointsReservationService.class);
    private final PointsService points = mock(PointsService.class);
    private final GrowthService growth = mock(GrowthService.class);
    private final RefundCompensationService refunds = mock(RefundCompensationService.class);
    private final MemberOrderPaymentService service = new MemberOrderPaymentService(
            finance, reservations, reservationService, points, growth, refunds);
    private final InOrder calls = inOrder(finance, reservations, reservationService, points, growth, refunds);
    private final OrderMemberVO order = new OrderMemberVO();

    @BeforeEach
    void setUp() {
        order.setOrderNo(ORDER_NO);
        order.setUserId(42L);
        order.setTotalAmount(new BigDecimal("12.99"));
    }

    @AfterEach
    void verifyAllCallsAccountedFor() {
        verifyNoMoreInteractions(finance, reservations, reservationService, points, growth, refunds);
    }

    @Test
    void fullyRefundedOrderStopsAfterLockedRefundCheck() {
        when(finance.isFullyRefunded(ORDER_NO)).thenReturn(true);

        service.confirmPayment(order);

        verifyLockedRefundCheck();
        verifyNoInteractions(reservations, reservationService, points, growth, refunds);
    }

    @Test
    void reservedPointsAreConfirmedBeforeRewardsAndPartialRefundSettlement() {
        givenReservation("RESERVED");

        service.confirmPayment(order);

        verifyReservationLookup();
        verifyConfirmation();
        verifyRewardsAndSettlement();
    }

    @Test
    void missingReservationSkipsConfirmationAndStillGrantsRewards() {
        service.confirmPayment(order);

        verifyReservationLookup();
        verifyNoInteractions(reservationService);
        verifyRewardsAndSettlement();
    }

    @Test
    void confirmedReservationIsNotConfirmedAgain() {
        givenReservation("CONFIRMED");

        service.confirmPayment(order);

        verifyReservationLookup();
        verifyNoInteractions(reservationService);
        verifyRewardsAndSettlement();
    }

    @Test
    void paymentBelowOneYuanStillSettlesWithoutRewards() {
        order.setTotalAmount(new BigDecimal("0.99"));

        service.confirmPayment(order);

        verifyReservationLookup();
        verifyNoInteractions(reservationService, points, growth);
        calls.verify(refunds).settlePendingPartialRefund(order);
    }

    @Test
    void confirmationFailurePropagatesWithoutRewardsOrSettlement() {
        givenReservation("RESERVED");
        IllegalStateException failure = new IllegalStateException("confirmation failed");
        doThrow(failure).when(reservationService).confirm(any());

        assertSame(failure, assertThrows(IllegalStateException.class, () -> service.confirmPayment(order)));

        verifyReservationLookup();
        verifyConfirmation();
        verifyNoInteractions(points, growth, refunds);
    }

    private void givenReservation(String status) {
        PointsReservation reservation = new PointsReservation();
        reservation.setReservationNo("R-456");
        reservation.setStatus(status);
        when(reservations.selectOne(any())).thenReturn(reservation);
    }

    private void verifyLockedRefundCheck() {
        calls.verify(finance).lockOrder(ORDER_NO);
        calls.verify(finance).isFullyRefunded(ORDER_NO);
    }

    private void verifyReservationLookup() {
        verifyLockedRefundCheck();
        calls.verify(reservations).selectOne(any());
    }

    private void verifyConfirmation() {
        calls.verify(reservationService).confirm(
                new PointsReservationConfirmRequest("R-456", "ORDER:O-123:SPEND"));
    }

    private void verifyRewardsAndSettlement() {
        calls.verify(points).earn(eq(42L), eq(12), eq("ORDER"), eq(ORDER_NO), eq("ORDER:O-123:EARN"), any());
        calls.verify(growth).add(eq(42L), eq(12), eq("ORDER"), eq(ORDER_NO), eq("ORDER:O-123:GROWTH"), any());
        calls.verify(refunds).settlePendingPartialRefund(order);
    }
}

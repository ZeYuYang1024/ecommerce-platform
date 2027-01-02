package com.ecommerce.member.service.impl;

import com.ecommerce.common.result.BusinessException;
import com.ecommerce.member.common.MemberErrorCode;
import com.ecommerce.member.entity.PointsConsumeDetail;
import com.ecommerce.member.entity.PointsReservation;
import com.ecommerce.member.entity.PointsTransaction;
import com.ecommerce.member.mapper.PointsConsumeDetailMapper;
import com.ecommerce.member.mapper.PointsReservationMapper;
import com.ecommerce.member.mapper.PointsTransactionMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PointsLotHoldTest {
    private static final Long USER_ID = 10001L;
    private static final Long RESERVATION_ID = 10L;
    private static final LocalDateTime EXPIRY = LocalDateTime.of(2099, 1, 1, 0, 0);

    @Mock
    private PointsReservationMapper reservations;
    @Mock
    private PointsConsumeDetailMapper details;
    @Mock
    private PointsTransactionMapper transactions;
    @InjectMocks
    private PointsServiceImpl service;

    @Test
    void holdShouldAccumulateUsageAndRecordOnlyNewConsumption() {
        stubReservation();
        PointsTransaction first = lot(101L, 100, 20, EXPIRY);
        PointsTransaction exhausted = lot(102L, 30, 30, EXPIRY);
        PointsTransaction second = lot(103L, 80, 0, EXPIRY.plusDays(1));
        PointsTransaction later = lot(104L, 60, 5, EXPIRY.plusDays(2));
        when(transactions.selectList(any())).thenReturn(List.of(first, exhausted, second, later));

        service.holdEarnLots(USER_ID, 120, "PR1");

        verify(transactions).updateById(same(first));
        verify(transactions).updateById(same(second));
        assertThat(first.getConsumedAmount()).isEqualTo(100);
        assertThat(second.getConsumedAmount()).isEqualTo(40);
        assertThat(exhausted.getConsumedAmount()).isEqualTo(30);
        assertThat(later.getConsumedAmount()).isEqualTo(5);

        ArgumentCaptor<PointsConsumeDetail> inserted = ArgumentCaptor.forClass(PointsConsumeDetail.class);
        verify(details, times(2)).insert(inserted.capture());
        List<PointsConsumeDetail> holds = inserted.getAllValues();
        assertDetail(holds.get(0), 101L, 80, EXPIRY);
        assertDetail(holds.get(1), 103L, 40, EXPIRY.plusDays(1));
        assertThat(holds.get(0).getId()).isNotEqualTo(holds.get(1).getId());
        verifyReadsAndNoOtherWrites();
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", " \t "})
    void missingNumberShouldSkipAllQueries(String number) {
        service.holdEarnLots(USER_ID, 120, number);

        verifyNoInteractions(reservations, details, transactions);
    }

    @Test
    void unknownReservationShouldSkipDetailsAndLots() {
        service.holdEarnLots(USER_ID, 120, "PR1");

        verify(reservations).selectOne(any());
        verifyNoMoreInteractions(reservations);
        verifyNoInteractions(details, transactions);
    }

    @Test
    void existingDetailShouldPreventRepeatedHold() {
        stubReservation();
        when(details.exists(any())).thenReturn(true);

        service.holdEarnLots(USER_ID, 120, "PR1");

        verify(reservations).selectOne(any());
        verify(details).exists(any());
        verifyNoMoreInteractions(reservations, details);
        verifyNoInteractions(transactions);
    }

    @Test
    void insufficientLotsShouldTriggerPartialWritesBeforeThrowing() {
        stubReservation();
        PointsTransaction first = lot(101L, 100, 20, EXPIRY);
        when(transactions.selectList(any())).thenReturn(List.of(first));

        BusinessException error = assertThrows(BusinessException.class,
                () -> service.holdEarnLots(USER_ID, 120, "PR1"));

        assertThat(error.getErrorCode()).isEqualTo(MemberErrorCode.POINTS_INSUFFICIENT);
        verify(transactions).updateById(same(first));
        assertThat(first.getConsumedAmount()).isEqualTo(100);
        ArgumentCaptor<PointsConsumeDetail> inserted = ArgumentCaptor.forClass(PointsConsumeDetail.class);
        verify(details).insert(inserted.capture());
        assertDetail(inserted.getValue(), 101L, 80, EXPIRY);
        verifyReadsAndNoOtherWrites();
    }

    private void verifyReadsAndNoOtherWrites() {
        verify(reservations).selectOne(any());
        verify(details).exists(any());
        verify(transactions).selectList(any());
        verifyNoMoreInteractions(reservations, details, transactions);
    }

    private void stubReservation() {
        PointsReservation reservation = new PointsReservation();
        reservation.setId(RESERVATION_ID);
        reservation.setReservationNo("PR1");
        reservation.setUserId(USER_ID);
        when(reservations.selectOne(any())).thenReturn(reservation);
    }

    private PointsTransaction lot(Long id, int amount, int consumed, LocalDateTime expiry) {
        PointsTransaction lot = new PointsTransaction();
        lot.setId(id);
        lot.setUserId(USER_ID);
        lot.setDirection("EARN");
        lot.setAmount(amount);
        lot.setConsumedAmount(consumed);
        lot.setExpireAt(expiry);
        return lot;
    }

    private void assertDetail(PointsConsumeDetail detail, Long lotId, int increment, LocalDateTime expiry) {
        assertThat(detail.getId()).isNotNull();
        assertThat(detail.getUserId()).isEqualTo(USER_ID);
        assertThat(detail.getReservationId()).isEqualTo(RESERVATION_ID);
        assertThat(detail.getEarnTxId()).isEqualTo(lotId);
        assertThat(detail.getConsumePoints()).isEqualTo(increment);
        assertThat(detail.getRestoredPoints()).isZero();
        assertThat(detail.getExpireAt()).isEqualTo(expiry);
    }
}

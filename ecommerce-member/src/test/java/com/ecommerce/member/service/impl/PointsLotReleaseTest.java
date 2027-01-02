package com.ecommerce.member.service.impl;

import com.ecommerce.member.entity.PointsConsumeDetail;
import com.ecommerce.member.entity.PointsTransaction;
import com.ecommerce.member.mapper.PointsConsumeDetailMapper;
import com.ecommerce.member.mapper.PointsTransactionMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PointsLotReleaseTest {

    private static final long RESERVATION_ID = 10L;
    private static final LocalDateTime EXPIRED = LocalDateTime.of(2000, 1, 1, 0, 0);
    private static final LocalDateTime FUTURE = LocalDateTime.of(2099, 1, 1, 0, 0);

    @Mock
    private PointsTransactionMapper transactions;

    @Mock
    private PointsConsumeDetailMapper details;

    @InjectMocks
    private PointsServiceImpl service;

    @Test
    void noDetailsShouldReturnLegacyAmount() {
        when(details.selectList(any())).thenReturn(List.of());

        assertThat(service.releaseEarnLots(RESERVATION_ID, 120)).isEqualTo(120);

        verify(details).selectList(any());
        verifyNoMoreInteractions(details, transactions);
    }

    @Test
    void allExpiredShouldReturnZeroWithoutLoadingLots() {
        PointsConsumeDetail first = hold(101L, 50, 0, EXPIRED);
        PointsConsumeDetail second = hold(102L, 70, 10, EXPIRED);
        when(details.selectList(any())).thenReturn(List.of(first, second));

        assertThat(service.releaseEarnLots(RESERVATION_ID, 120)).isZero();

        assertThat(first.getRestoredPoints()).isZero();
        assertThat(second.getRestoredPoints()).isEqualTo(10);
        verify(details).selectList(any());
        verifyNoMoreInteractions(details, transactions);
    }

    @Test
    void mixedHoldsShouldReleaseOutstandingPointsIncludingReversedLot() {
        PointsConsumeDetail expired = hold(101L, 50, 0, EXPIRED);
        PointsConsumeDetail partial = hold(102L, 40, 15, null);
        PointsConsumeDetail reversed = hold(103L, 30, 0, FUTURE);
        PointsTransaction activeLot = lot(102L, 60);
        PointsTransaction reversedLot = lot(103L, 45);
        when(details.selectList(any())).thenReturn(List.of(expired, partial, reversed));
        when(transactions.selectOne(any())).thenReturn(activeLot, reversedLot);
        when(transactions.exists(any())).thenReturn(false, true);

        // Current behavior counts the reversed hold without reducing its lot's consumed amount.
        assertThat(service.releaseEarnLots(RESERVATION_ID, 120)).isEqualTo(25 + 30);

        assertThat(expired.getRestoredPoints()).isZero();
        assertThat(partial.getRestoredPoints()).isEqualTo(40);
        assertThat(reversed.getRestoredPoints()).isEqualTo(30);
        assertThat(activeLot.getConsumedAmount()).isEqualTo(35);
        assertThat(reversedLot.getConsumedAmount()).isEqualTo(45);
        verify(details).selectList(any());
        verify(transactions, times(2)).selectOne(any());
        verify(transactions, times(2)).exists(any());
        verify(transactions).updateById(same(activeLot));
        verify(details).updateById(same(partial));
        verify(details).updateById(same(reversed));
        verifyNoMoreInteractions(details, transactions);
    }

    @Test
    void missingLotShouldFailWithoutUpdates() {
        assertInvalidHold(hold(101L, 40, 10, FUTURE), null);
    }

    @Test
    void restoredAboveConsumedShouldFailWithoutUpdates() {
        assertInvalidHold(hold(101L, 40, 41, FUTURE), lot(101L, 60));
    }

    @Test
    void insufficientConsumedAmountShouldFailWithoutUpdates() {
        assertInvalidHold(hold(101L, 40, 10, FUTURE), lot(101L, 29));
    }

    private void assertInvalidHold(PointsConsumeDetail hold, PointsTransaction lot) {
        when(details.selectList(any())).thenReturn(List.of(hold));
        when(transactions.selectOne(any())).thenReturn(lot);

        assertThatIllegalStateException().isThrownBy(() -> service.releaseEarnLots(RESERVATION_ID, 40));

        verify(details).selectList(any());
        verify(transactions).selectOne(any());
        verifyNoMoreInteractions(details, transactions);
    }

    private PointsConsumeDetail hold(long lotId, int consumed, int restored, LocalDateTime expiry) {
        PointsConsumeDetail hold = new PointsConsumeDetail();
        hold.setReservationId(RESERVATION_ID);
        hold.setEarnTxId(lotId);
        hold.setConsumePoints(consumed);
        hold.setRestoredPoints(restored);
        hold.setExpireAt(expiry);
        return hold;
    }

    private PointsTransaction lot(long id, int consumed) {
        PointsTransaction lot = new PointsTransaction();
        lot.setId(id);
        lot.setConsumedAmount(consumed);
        return lot;
    }
}

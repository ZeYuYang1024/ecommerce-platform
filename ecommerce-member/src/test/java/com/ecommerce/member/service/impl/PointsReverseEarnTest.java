package com.ecommerce.member.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.ecommerce.common.result.BusinessException;
import com.ecommerce.member.entity.MemberProfile;
import com.ecommerce.member.entity.PointsTransaction;
import com.ecommerce.member.mapper.MemberProfileMapper;
import com.ecommerce.member.mapper.PointsTransactionMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PointsReverseEarnTest {

    @Mock private PointsTransactionMapper transactions;
    @Mock private MemberProfileMapper profiles;
    @InjectMocks private PointsServiceImpl service;
    @Captor private ArgumentCaptor<LambdaUpdateWrapper<MemberProfile>> updateCaptor;
    @Captor private ArgumentCaptor<PointsTransaction> reversalCaptor;

    private final PointsTransaction original = transaction(100);

    @BeforeAll
    static void initProfileMetadata() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), "profile"),
                MemberProfile.class);
    }

    @BeforeEach
    void setUp() {
        original.setId(101L);
        original.setUserId(10001L);
        when(transactions.selectList(any())).thenReturn(List.of(transaction(10), transaction(15)));
    }

    @Test
    void deductsOnlyOutstandingAmountWhenConsumptionIsNull() {
        givenProfileUpdate(1);

        reverse(60);

        assertReversal(35, 85L, 35, "ORDER:ORD-1:EARN_REVERSED:60");
    }

    @Test
    void capsTargetAtUnexpiredPointsAndConsumptionAtOriginalAmount() {
        original.setConsumedAmount(80);
        when(transactions.selectOne(any())).thenReturn(transaction(30));
        givenProfileUpdate(1);

        reverse(100);

        assertReversal(45, 75L, 100, "ORDER:ORD-1:EARN_REVERSED:100");
    }

    @ParameterizedTest
    @ValueSource(ints = {25, 20})
    void skipsProfileLookupAndWritesWhenTargetAlreadyCovered(int target) {
        reverse(target);

        verifyNoInteractions(profiles);
        assertBatchUnchangedAndNoTransactionWrites();
    }

    @Test
    void missingProfileStopsBeforeAnyWrite() {
        BusinessException error = assertThrows(BusinessException.class, () -> reverse(60));

        assertThat(error.getErrorCode().getCode()).isEqualTo(10020001);
        verify(profiles).selectOne(any());
        verifyNoMoreInteractions(profiles);
        assertBatchUnchangedAndNoTransactionWrites();
    }

    @Test
    void versionConflictStopsBeforeBatchAndLedgerWrites() {
        givenProfileUpdate(0);

        BusinessException error = assertThrows(BusinessException.class, () -> reverse(60));

        assertThat(error.getErrorCode().getCode()).isEqualTo(10020007);
        assertProfileUpdate(35);
        assertBatchUnchangedAndNoTransactionWrites();
    }

    private static PointsTransaction transaction(int amount) {
        PointsTransaction tx = new PointsTransaction();
        tx.setAmount(amount);
        return tx;
    }

    private void givenProfileUpdate(int rows) {
        MemberProfile profile = new MemberProfile();
        profile.setId(42L);
        profile.setUserId(10001L);
        profile.setAvailablePoints(120L);
        profile.setVersion(3L);
        when(profiles.selectOne(any())).thenReturn(profile);
        when(profiles.update(isNull(), any())).thenReturn(rows);
    }

    private void reverse(int target) {
        service.reverseEarn(original, "ORD-1", target, "ORDER:ORD-1:EARN_REVERSED:" + target);
    }

    private void assertProfileUpdate(int amount) {
        verify(profiles).selectOne(any());
        verify(profiles).update(isNull(), updateCaptor.capture());
        verifyNoMoreInteractions(profiles);
        LambdaUpdateWrapper<MemberProfile> update = updateCaptor.getValue();
        String where = update.getSqlSegment();
        for (var entry : update.getParamNameValuePairs().entrySet()) {
            where = where.replace("#{ew.paramNameValuePairs." + entry.getKey() + "}", entry.getValue().toString());
        }
        assertThat(where).isEqualTo("(id = 42 AND version = 3)");
        assertThat(update.getSqlSet().split(",\\s*")).containsExactlyInAnyOrder(
                "available_points = available_points - " + amount, "version = version + 1");
    }

    private void assertReversal(int amount, long balance, int consumed, String key) {
        assertProfileUpdate(amount);
        verify(transactions).updateById(same(original));
        assertThat(original.getConsumedAmount()).isEqualTo(consumed);
        verify(transactions).insert(reversalCaptor.capture());
        PointsTransaction reversal = reversalCaptor.getValue();
        assertThat(reversal.getId()).isPositive().isNotEqualTo(101L);
        assertThat(reversal.getUserId()).isEqualTo(10001L);
        assertThat(reversal.getAmount()).isEqualTo(amount);
        assertThat(reversal.getBalanceAfter()).isEqualTo(balance);
        assertThat(reversal.getSourceType()).isEqualTo("REFUND");
        assertThat(reversal.getSourceId()).isEqualTo("ORD-1");
        assertThat(reversal.getDirection()).isEqualTo("SPEND");
        assertThat(reversal.getBizKey()).isEqualTo(key);
        assertThat(reversal.getReversalOfTxId()).isEqualTo(101L);
    }

    private void assertBatchUnchangedAndNoTransactionWrites() {
        assertThat(original.getConsumedAmount()).isNull();
        verify(transactions).selectList(any());
        verify(transactions).selectOne(any());
        verifyNoMoreInteractions(transactions);
    }
}

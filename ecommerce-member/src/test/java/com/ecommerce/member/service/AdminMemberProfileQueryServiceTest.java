package com.ecommerce.member.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ecommerce.member.dto.response.MemberProfileVO;
import com.ecommerce.member.entity.MemberLevel;
import com.ecommerce.member.entity.MemberProfile;
import com.ecommerce.member.mapper.MemberLevelMapper;
import com.ecommerce.member.mapper.MemberProfileMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.times;

@ExtendWith(MockitoExtension.class)
class AdminMemberProfileQueryServiceTest {
    @Mock private MemberProfileMapper profiles;
    @Mock private MemberLevelMapper levels;
    @InjectMocks private AdminMemberProfileQueryService service;

    @BeforeAll
    static void initTables() {
        for (Class<?> type : List.of(MemberLevel.class, MemberProfile.class)) {
            TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), type.getName()), type);
        }
    }

    @Test
    void detailReadsOnlyCurrentLevelAndReturnsNullForMissingProfile() {
        MemberProfile profile = profile(1, 3001);
        MemberLevel level = buildLevel();
        when(profiles.selectOne(any())).thenAnswer(call -> {
            assertCondition(call.getArgument(0), "user_id =", 1L);
            return profile;
        }).thenReturn(null);
        when(levels.selectById(3001L)).thenReturn(level);

        MemberProfileVO detail = service.getProfile(1L);
        assertProfile(detail, profile, level);
        assertThat(detail.getNextLevelGrowth()).isNull();
        assertThat(service.getProfile(2L)).isNull();
        verify(levels).selectById(3001L);
        verifyNoMoreInteractions(levels);
    }

    @Test
    void repeatedLevelsShareLookupsOnlyWithinOnePage() {
        MemberProfile first = profile(7, 3001);
        MemberLevel silver = buildLevel();
        MemberLevel top = new MemberLevel();
        top.setId(3002L);
        top.setSortOrder(3);
        top.setGrowthThreshold(5000L);
        when(profiles.selectPage(any(Page.class), any())).thenAnswer(call -> {
            Page<MemberProfile> page = call.getArgument(0);
            page.setTotal(18);
            return page.setRecords(List.of(first, profile(4, 3002), profile(2, 99),
                    profile(9, 3001), profile(8, 99), profile(6, 3002)));
        });
        when(levels.selectById(3001L)).thenReturn(silver, null);
        when(levels.selectById(3002L)).thenReturn(top);
        when(levels.selectList(any())).thenAnswer(call -> {
            assertCondition(call.getArgument(0), "sort_order >", 2);
            LambdaQueryWrapper<MemberLevel> query = call.getArgument(0);
            assertThat(query.getSqlSegment()).contains("ORDER BY sort_order ASC LIMIT 1");
            return List.of(top);
        }).thenAnswer(call -> {
            assertCondition(call.getArgument(0), "sort_order >", 3);
            return List.of();
        });

        var page = service.listProfiles(2, 6, null);
        assertThat(page.getCurrent()).isEqualTo(2);
        assertThat(page.getSize()).isEqualTo(6);
        assertThat(page.getTotal()).isEqualTo(18);
        var rows = page.getRecords();
        assertThat(rows).extracting(MemberProfileVO::getUserId).containsExactly(7L, 4L, 2L, 9L, 8L, 6L);
        assertThat(rows).extracting(MemberProfileVO::getNextLevelGrowth)
                .containsExactly(5000L, null, null, 5000L, null, null);
        assertProfile(rows.getFirst(), first, silver);
        assertThat(rows.get(3).getLevel()).isNotSameAs(rows.getFirst().getLevel()).isEqualTo(rows.getFirst().getLevel());
        assertThat(rows.get(2).getLevel()).isNull();
        assertThat(rows.get(4).getLevel()).isNull();
        assertThat(rows.get(5).getLevel().getId()).isEqualTo(3002L);
        verify(levels).selectById(3001L);
        verify(levels).selectById(3002L);
        verify(levels).selectById(99L);
        verify(levels, times(2)).selectList(any());

        var refreshed = service.listProfiles(2, 6, null).getRecords().getFirst();
        assertThat(refreshed.getLevel()).isNull();
        assertThat(refreshed.getNextLevelGrowth()).isNull();
        verify(levels, times(2)).selectById(99L);
        verify(levels, times(3)).selectList(any());
    }

    @Test
    void onlyKnownLevelCodeRestrictsProfiles() {
        when(levels.selectOne(any())).thenAnswer(call -> {
            assertCondition(call.getArgument(0), "level_code =", "SILVER");
            return buildLevel();
        }).thenReturn(null);
        when(profiles.selectPage(any(Page.class), any())).thenAnswer(call -> {
            assertCondition(call.getArgument(1), "level_id =", 3001L);
            return call.getArgument(0);
        }).thenAnswer(call -> {
            LambdaQueryWrapper<MemberProfile> query = call.getArgument(1);
            assertThat(query.getSqlSegment()).isEmpty();
            return call.getArgument(0);
        });
        for (String code : List.of("SILVER", "UNKNOWN", "")) {
            service.listProfiles(1, 20, code);
        }
        verify(levels, times(2)).selectOne(any());
        verify(profiles, times(3)).selectPage(any(Page.class), any());
    }

    private void assertCondition(LambdaQueryWrapper<?> query, String sql, Object value) {
        assertThat(query.getSqlSegment()).contains(sql);
        assertThat(query.getParamNameValuePairs().values()).containsExactly(value);
    }

    private void assertProfile(MemberProfileVO vo, MemberProfile profile, MemberLevel level) {
        assertThat(vo).usingRecursiveComparison().ignoringFields("level", "nextLevelGrowth").isEqualTo(profile);
        assertThat(vo.getLevel()).usingRecursiveComparison()
                .withComparatorForType(BigDecimal::compareTo, BigDecimal.class).isEqualTo(level);
    }

    private MemberProfile profile(long userId, long levelId) {
        MemberProfile profile = new MemberProfile();
        profile.setUserId(userId);
        profile.setLevelId(levelId);
        profile.setGrowthValue(100L);
        profile.setTotalGrowthValue(300L);
        profile.setAvailablePoints(20L);
        profile.setTotalEarnedPoints(40L);
        profile.setTotalSpentPoints(10L);
        return profile;
    }

    private MemberLevel buildLevel() {
        MemberLevel level = new MemberLevel();
        level.setId(3001L);
        level.setIconUrl("silver.png");
        level.setName("Silver");
        level.setLevelCode("SILVER");
        level.setSortOrder(2);
        level.setGrowthThreshold(1000L);
        level.setPointsMultiplier(new BigDecimal("1.20"));
        level.setBirthdayGiftPoints(50);
        level.setDiscountRate(new BigDecimal("0.98"));
        level.setFreeShipping(1);
        level.setPrioritySupport(1);
        level.setEarlyAccess(1);
        level.setDescription("silver-desc");
        return level;
    }
}

package com.ecommerce.member.controller;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.ecommerce.common.exception.GlobalExceptionHandler;
import com.ecommerce.member.common.MemberErrorCode;
import com.ecommerce.member.entity.MemberLevel;
import com.ecommerce.member.entity.MemberProfile;
import com.ecommerce.member.mapper.MemberLevelMapper;
import com.ecommerce.member.mapper.MemberProfileMapper;
import com.ecommerce.member.service.CheckInService;
import com.ecommerce.member.service.GrowthService;
import com.ecommerce.member.service.MemberProfileQueryService;
import com.ecommerce.member.service.PointsService;
import com.ecommerce.member.service.impl.LevelServiceImpl;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class MemberProfileHttpTest {
    private static final String PATH = "/api/v1/member/profile";
    private final MemberProfileMapper profiles = mock(MemberProfileMapper.class);
    private final MemberLevelMapper levels = mock(MemberLevelMapper.class);
    private MockMvc mvc;

    @BeforeAll
    static void initializeLambdaColumns() {
        var assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "profile-test");
        TableInfoHelper.initTableInfo(assistant, MemberProfile.class);
        TableInfoHelper.initTableInfo(assistant, MemberLevel.class);
    }

    @BeforeEach
    void setUp() {
        var service = new MemberProfileQueryService(profiles, levels, new LevelServiceImpl(levels, profiles));
        var controller = new MemberController(mock(PointsService.class), mock(GrowthService.class),
                service, mock(CheckInService.class));
        mvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    @Test
    void requiresIdentityHeader() throws Exception {
        mvc.perform(get(PATH).param("userId", "11")).andExpect(status().isBadRequest());
        verifyNoInteractions(profiles, levels);
    }

    @Test
    void queriesOnlyHeaderUserAcrossAlternatingRequests() throws Exception {
        MemberProfile first = profile(11L, 31L);
        MemberProfile second = profile(22L, 42L);
        when(profiles.selectOne(any())).thenReturn(first, second, first);
        when(levels.selectById(7L)).thenReturn(level(4, "GOLD", 500L));

        for (MemberProfile expected : List.of(first, second, first)) {
            long userId = expected.getUserId();
            mvc.perform(get(PATH).header("X-User-Id", userId).param("userId", userId == 11 ? "22" : "11"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.userId").value(userId))
                    .andExpect(jsonPath("$.data.availablePoints").value(expected.getAvailablePoints()));
        }

        ArgumentCaptor<LambdaQueryWrapper<MemberProfile>> queries = ArgumentCaptor.captor();
        verify(profiles, times(3)).selectOne(queries.capture());
        verifyNoMoreInteractions(profiles);
        var captured = queries.getAllValues();
        assertQuery(captured.get(0), "(user_id = ?)", 11L);
        assertQuery(captured.get(1), "(user_id = ?)", 22L);
        assertQuery(captured.get(2), "(user_id = ?)", 11L);
    }

    @Test
    void mapsCurrentLevelAndUsesNextHigherSortOrder() throws Exception {
        MemberLevel gold = level(4, "GOLD", 500L);
        gold.setName("Gold");
        gold.setPointsMultiplier(new BigDecimal("1.5"));
        gold.setBirthdayGiftPoints(50);
        gold.setDiscountRate(new BigDecimal("0.9"));
        gold.setFreeShipping(1);
        gold.setPrioritySupport(0);
        gold.setEarlyAccess(1);
        gold.setIconUrl("/gold.png");
        gold.setDescription("Gold benefits");
        when(profiles.selectOne(any())).thenReturn(profile(11L, 31L));
        when(levels.selectById(7L)).thenReturn(gold);
        when(levels.selectList(any())).thenReturn(List.of(level(9, "VIP", 1200L)));

        requestProfile().andExpect(content().json("""
                {"code":200,"message":"success","data":{
                  "userId":11,"growthValue":600,"totalGrowthValue":800,"availablePoints":31,
                  "totalEarnedPoints":100,"totalSpentPoints":69,"nextLevelGrowth":1200,
                  "level":{"id":7,"name":"Gold","levelCode":"GOLD","sortOrder":4,
                    "growthThreshold":500,"pointsMultiplier":1.5,"birthdayGiftPoints":50,
                    "discountRate":0.9,"freeShipping":1,"prioritySupport":0,"earlyAccess":1,
                    "iconUrl":"/gold.png","description":"Gold benefits"}}}
                """));
        verify(levels).selectById(7L);
        verify(levels, never()).selectOne(any());
        verifyNextLevelQuery(4);
    }

    @Test
    void missingProfileReturnsZeroBalancesWithoutCreatingProfile() throws Exception {
        stubDefaultLevel();
        requestProfile().andExpect(content().json("""
                {"code":200,"data":{"userId":11,"level":{"levelCode":"REGULAR"},
                  "growthValue":0,"totalGrowthValue":0,"availablePoints":0,
                  "totalEarnedPoints":0,"totalSpentPoints":0,"nextLevelGrowth":500}}
                """));
        verify(profiles).selectOne(any());
        verifyNoMoreInteractions(profiles);
        verifyNextLevelQuery(1);
    }

    @Test
    void missingLevelPreservesBalancesAndNulls() throws Exception {
        MemberProfile profile = profile(11L, 31L);
        profile.setTotalGrowthValue(null);
        when(profiles.selectOne(any())).thenReturn(profile);
        stubDefaultLevel();
        requestProfile().andExpect(content().json("""
                {"code":200,"data":{"userId":11,"level":{"levelCode":"REGULAR"},
                  "growthValue":600,"totalGrowthValue":null,"availablePoints":31,
                  "totalEarnedPoints":100,"totalSpentPoints":69,"nextLevelGrowth":500}}
                """));
        verify(levels).selectById(7L);
        verifyNextLevelQuery(1);
    }

    @Test
    void highestLevelHasNoNextThreshold() throws Exception {
        when(profiles.selectOne(any())).thenReturn(profile(11L, 31L));
        when(levels.selectById(7L)).thenReturn(level(9, "VIP", 1200L));
        requestProfile().andExpect(content().json("""
                {"code":200,"data":{"level":{"levelCode":"VIP"},"nextLevelGrowth":null}}
                """));
        verifyNextLevelQuery(9);
    }

    @Test
    void missingRegularPropagatesLevelNotFound() throws Exception {
        requestProfile().andExpect(jsonPath("$.code").value(MemberErrorCode.LEVEL_NOT_FOUND.getCode()));
        ArgumentCaptor<LambdaQueryWrapper<MemberLevel>> query = ArgumentCaptor.captor();
        verify(levels).selectOne(query.capture());
        assertQuery(query.getValue(), "(level_code = ?)", "REGULAR");
    }

    private ResultActions requestProfile() throws Exception {
        return mvc.perform(get(PATH).header("X-User-Id", 11L)).andExpect(status().isOk());
    }

    private void stubDefaultLevel() {
        when(levels.selectOne(any())).thenReturn(level(1, "REGULAR", 0L));
        when(levels.selectList(any())).thenReturn(List.of(level(4, "GOLD", 500L)));
    }

    private void verifyNextLevelQuery(int order) {
        ArgumentCaptor<LambdaQueryWrapper<MemberLevel>> query = ArgumentCaptor.captor();
        verify(levels).selectList(query.capture());
        assertQuery(query.getValue(), "(sort_order > ?) ORDER BY sort_order ASC LIMIT 1", order);
    }

    private static void assertQuery(LambdaQueryWrapper<?> query, String sql, Object value) {
        String segment = query.getSqlSegment().replaceAll("#\\{[^}]+}", "?");
        assertThat(segment).isEqualToNormalizingWhitespace(sql);
        assertThat(query.getParamNameValuePairs().values()).containsExactly(value);
    }

    private static MemberProfile profile(long userId, long points) {
        MemberProfile profile = new MemberProfile();
        profile.setUserId(userId);
        profile.setLevelId(7L);
        profile.setGrowthValue(600L);
        profile.setTotalGrowthValue(800L);
        profile.setAvailablePoints(points);
        profile.setTotalEarnedPoints(100L);
        profile.setTotalSpentPoints(69L);
        return profile;
    }

    private static MemberLevel level(int order, String code, long threshold) {
        MemberLevel level = new MemberLevel();
        level.setId(7L);
        level.setSortOrder(order);
        level.setLevelCode(code);
        level.setGrowthThreshold(threshold);
        return level;
    }
}

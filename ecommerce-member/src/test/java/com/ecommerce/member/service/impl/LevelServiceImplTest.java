package com.ecommerce.member.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ecommerce.member.entity.MemberLevel;
import com.ecommerce.member.entity.MemberProfile;
import com.ecommerce.member.mapper.MemberLevelMapper;
import com.ecommerce.member.mapper.MemberProfileMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class LevelServiceImplTest {

    @Mock
    private MemberLevelMapper memberLevelMapper;
    @Mock
    private MemberProfileMapper memberProfileMapper;
    @InjectMocks
    private LevelServiceImpl service;

    @Test
    void checkUpgradeShouldUseGrowthThresholdInsteadOfDisplayOrder() {
        MemberLevel lowerThreshold = level(1L, 2, 500L);
        MemberLevel higherThreshold = level(2L, 1, 1500L);
        MemberProfile profile = new MemberProfile();
        profile.setUserId(100L);
        profile.setLevelId(1L);

        when(memberLevelMapper.selectList(any(LambdaQueryWrapper.class)))
                .thenReturn(List.of(higherThreshold, lowerThreshold));
        when(memberProfileMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(profile);
        when(memberProfileMapper.updateById(profile)).thenReturn(1);

        service.checkUpgrade(100L, 2000L);

        assertThat(profile.getLevelId()).isEqualTo(2L);
        verify(memberLevelMapper).selectList(any(LambdaQueryWrapper.class));
    }

    private MemberLevel level(Long id, int sortOrder, long threshold) {
        MemberLevel level = new MemberLevel();
        level.setId(id);
        level.setLevelCode("LEVEL_" + id);
        level.setSortOrder(sortOrder);
        level.setGrowthThreshold(threshold);
        return level;
    }
}

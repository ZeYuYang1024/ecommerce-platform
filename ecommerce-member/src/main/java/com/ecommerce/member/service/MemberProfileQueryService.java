package com.ecommerce.member.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ecommerce.member.dto.response.MemberLevelVO;
import com.ecommerce.member.dto.response.MemberProfileVO;
import com.ecommerce.member.entity.MemberLevel;
import com.ecommerce.member.entity.MemberProfile;
import com.ecommerce.member.mapper.MemberLevelMapper;
import com.ecommerce.member.mapper.MemberProfileMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class MemberProfileQueryService {

    private final MemberProfileMapper memberProfileMapper;
    private final MemberLevelMapper memberLevelMapper;
    private final LevelService levelService;

    public MemberProfileVO profile(Long userId) {
        MemberProfile profile = memberProfileMapper.selectOne(
                new LambdaQueryWrapper<MemberProfile>().eq(MemberProfile::getUserId, userId));

        MemberProfileVO vo = new MemberProfileVO();
        vo.setUserId(userId);

        if (profile == null) {
            // 返回默认 REGULAR 视图
            MemberLevel defaultLevel = levelService.getDefaultLevel();
            vo.setLevel(toLevelVO(defaultLevel));
            vo.setGrowthValue(0L);
            vo.setTotalGrowthValue(0L);
            vo.setAvailablePoints(0L);
            vo.setTotalEarnedPoints(0L);
            vo.setTotalSpentPoints(0L);
            vo.setNextLevelGrowth(getNextLevelThreshold(defaultLevel));
            return vo;
        }

        MemberLevel currentLevel = memberLevelMapper.selectById(profile.getLevelId());
        if (currentLevel == null) {
            currentLevel = levelService.getDefaultLevel();
        }

        vo.setLevel(toLevelVO(currentLevel));
        vo.setGrowthValue(profile.getGrowthValue());
        vo.setTotalGrowthValue(profile.getTotalGrowthValue());
        vo.setAvailablePoints(profile.getAvailablePoints());
        vo.setTotalEarnedPoints(profile.getTotalEarnedPoints());
        vo.setTotalSpentPoints(profile.getTotalSpentPoints());
        vo.setNextLevelGrowth(getNextLevelThreshold(currentLevel));
        return vo;
    }

    private MemberLevelVO toLevelVO(MemberLevel level) {
        if (level == null) return null;
        MemberLevelVO vo = new MemberLevelVO();
        vo.setId(level.getId());
        vo.setName(level.getName());
        vo.setLevelCode(level.getLevelCode());
        vo.setSortOrder(level.getSortOrder());
        vo.setGrowthThreshold(level.getGrowthThreshold());
        vo.setPointsMultiplier(level.getPointsMultiplier());
        vo.setBirthdayGiftPoints(level.getBirthdayGiftPoints());
        vo.setDiscountRate(level.getDiscountRate());
        vo.setFreeShipping(level.getFreeShipping());
        vo.setPrioritySupport(level.getPrioritySupport());
        vo.setEarlyAccess(level.getEarlyAccess());
        vo.setIconUrl(level.getIconUrl());
        vo.setDescription(level.getDescription());
        return vo;
    }

    private Long getNextLevelThreshold(MemberLevel currentLevel) {
        MemberLevel nextLevel = memberLevelMapper.selectList(
                new LambdaQueryWrapper<MemberLevel>()
                        .gt(MemberLevel::getSortOrder, currentLevel.getSortOrder())
                        .orderByAsc(MemberLevel::getSortOrder)
                        .last("LIMIT 1"))
                .stream().findFirst().orElse(null);
        return nextLevel != null ? nextLevel.getGrowthThreshold() : null;
    }
}

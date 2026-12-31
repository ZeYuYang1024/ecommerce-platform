package com.ecommerce.member.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ecommerce.member.dto.response.MemberLevelVO;
import com.ecommerce.member.dto.response.MemberProfileVO;
import com.ecommerce.member.entity.MemberLevel;
import com.ecommerce.member.entity.MemberProfile;
import com.ecommerce.member.mapper.MemberLevelMapper;
import com.ecommerce.member.mapper.MemberProfileMapper;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.Map;

@Service
public class AdminMemberProfileQueryService {

    private final MemberProfileMapper memberProfileMapper;
    private final MemberLevelMapper memberLevelMapper;

    public AdminMemberProfileQueryService(MemberProfileMapper memberProfileMapper, MemberLevelMapper memberLevelMapper) {
        this.memberProfileMapper = memberProfileMapper;
        this.memberLevelMapper = memberLevelMapper;
    }

    public IPage<MemberProfileVO> listProfiles(int page, int size, String levelCode) {
        Page<MemberProfile> p = new Page<>(page, size);
        LambdaQueryWrapper<MemberProfile> wrapper = new LambdaQueryWrapper<>();

        // 按等级筛选
        if (levelCode != null && !levelCode.isEmpty()) {
            MemberLevel level = memberLevelMapper.selectOne(
                    new LambdaQueryWrapper<MemberLevel>().eq(MemberLevel::getLevelCode, levelCode));
            if (level != null) {
                wrapper.eq(MemberProfile::getLevelId, level.getId());
            }
        }

        IPage<MemberProfile> result = memberProfileMapper.selectPage(p, wrapper);

        Map<Long, LevelInfo> levels = new HashMap<>();
        return result.convert(profile -> {
            LevelInfo info = levels.computeIfAbsent(profile.getLevelId(), this::loadLevel);
            MemberProfileVO vo = toProfileVO(profile, info.level());
            vo.setNextLevelGrowth(info.nextGrowth());
            return vo;
        });
    }

    private record LevelInfo(MemberLevel level, Long nextGrowth) {}

    private LevelInfo loadLevel(Long levelId) {
        MemberLevel level = memberLevelMapper.selectById(levelId);
        if (level == null) {
            return new LevelInfo(null, null);
        }
        Long nextGrowth = memberLevelMapper.selectList(
                new LambdaQueryWrapper<MemberLevel>()
                        .gt(MemberLevel::getSortOrder, level.getSortOrder())
                        .orderByAsc(MemberLevel::getSortOrder)
                        .last("LIMIT 1"))
                .stream().findFirst().map(MemberLevel::getGrowthThreshold).orElse(null);
        return new LevelInfo(level, nextGrowth);
    }

    public MemberProfileVO getProfile(Long userId) {
        MemberProfile profile = memberProfileMapper.selectOne(
                new LambdaQueryWrapper<MemberProfile>().eq(MemberProfile::getUserId, userId));
        return profile == null ? null : toProfileVO(profile, memberLevelMapper.selectById(profile.getLevelId()));
    }

    private MemberProfileVO toProfileVO(MemberProfile profile, MemberLevel level) {
        MemberProfileVO vo = new MemberProfileVO();
        vo.setUserId(profile.getUserId());
        if (level != null) {
            vo.setLevel(toLevelVO(level));
        }

        vo.setGrowthValue(profile.getGrowthValue());
        vo.setTotalGrowthValue(profile.getTotalGrowthValue());
        vo.setAvailablePoints(profile.getAvailablePoints());
        vo.setTotalEarnedPoints(profile.getTotalEarnedPoints());
        vo.setTotalSpentPoints(profile.getTotalSpentPoints());
        return vo;
    }

    private MemberLevelVO toLevelVO(MemberLevel level) {
        MemberLevelVO levelVO = new MemberLevelVO();
        levelVO.setId(level.getId());
        levelVO.setName(level.getName());
        levelVO.setLevelCode(level.getLevelCode());
        levelVO.setSortOrder(level.getSortOrder());
        levelVO.setGrowthThreshold(level.getGrowthThreshold());
        levelVO.setPointsMultiplier(level.getPointsMultiplier());
        levelVO.setBirthdayGiftPoints(level.getBirthdayGiftPoints());
        levelVO.setDiscountRate(level.getDiscountRate());
        levelVO.setFreeShipping(level.getFreeShipping());
        levelVO.setPrioritySupport(level.getPrioritySupport());
        levelVO.setEarlyAccess(level.getEarlyAccess());
        levelVO.setIconUrl(level.getIconUrl());
        levelVO.setDescription(level.getDescription());
        return levelVO;
    }
}

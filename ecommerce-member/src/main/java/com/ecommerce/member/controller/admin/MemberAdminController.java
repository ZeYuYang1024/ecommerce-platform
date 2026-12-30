package com.ecommerce.member.controller.admin;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ecommerce.common.result.Result;
import com.ecommerce.member.dto.request.LevelUpdateRequest;
import com.ecommerce.member.dto.request.PointsGrantRequest;
import com.ecommerce.member.dto.response.MemberLevelVO;
import com.ecommerce.member.dto.response.MemberProfileVO;
import com.ecommerce.member.dto.response.PointsTransactionVO;
import com.ecommerce.member.entity.PointsTransaction;
import com.ecommerce.member.mapper.PointsTransactionMapper;
import com.ecommerce.member.service.AdminMemberProfileQueryService;
import com.ecommerce.member.service.LevelService;
import com.ecommerce.member.service.PointsService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/v1/admin/member")
public class MemberAdminController {

    private final LevelService levelService;
    private final PointsService pointsService;
    private final AdminMemberProfileQueryService profileQueryService;
    private final PointsTransactionMapper pointsTransactionMapper;

    public MemberAdminController(LevelService levelService, PointsService pointsService,
                                 AdminMemberProfileQueryService profileQueryService,
                                 PointsTransactionMapper pointsTransactionMapper) {
        this.levelService = levelService;
        this.pointsService = pointsService;
        this.profileQueryService = profileQueryService;
        this.pointsTransactionMapper = pointsTransactionMapper;
    }

    @GetMapping("/levels")
    public Result<List<MemberLevelVO>> listLevels() {
        return Result.ok(levelService.getAllLevels());
    }

    @PutMapping("/levels/{id}")
    public Result<Void> updateLevel(@PathVariable Long id, @Valid @RequestBody LevelUpdateRequest request) {
        MemberLevelVO vo = new MemberLevelVO();
        vo.setName(request.getName());
        vo.setGrowthThreshold(request.getGrowthThreshold());
        vo.setPointsMultiplier(request.getPointsMultiplier());
        vo.setBirthdayGiftPoints(request.getBirthdayGiftPoints());
        vo.setDiscountRate(request.getDiscountRate());
        vo.setFreeShipping(request.getFreeShipping());
        vo.setPrioritySupport(request.getPrioritySupport());
        vo.setEarlyAccess(request.getEarlyAccess());
        vo.setIconUrl(request.getIconUrl());
        vo.setDescription(request.getDescription());
        levelService.updateLevel(id, vo);
        return Result.ok();
    }

    @GetMapping("/profiles")
    public Result<IPage<MemberProfileVO>> listProfiles(
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) String levelCode,
            @RequestParam(required = false) String keyword) {

        return Result.ok(profileQueryService.listProfiles(page, size, levelCode));
    }

    @GetMapping("/profiles/{userId}")
    public Result<MemberProfileVO> getProfile(@PathVariable Long userId) {
        MemberProfileVO profile = profileQueryService.getProfile(userId);
        return profile == null ? Result.fail(404, "会员档案不存在") : Result.ok(profile);
    }

    @GetMapping("/points/transactions")
    public Result<IPage<PointsTransactionVO>> listPointsTransactions(
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) Long userId,
            @RequestParam(required = false) String sourceType) {

        Page<PointsTransaction> p = new Page<>(page, size);
        LambdaQueryWrapper<PointsTransaction> wrapper = new LambdaQueryWrapper<>();
        if (userId != null) {
            wrapper.eq(PointsTransaction::getUserId, userId);
        }
        if (sourceType != null && !sourceType.isEmpty()) {
            wrapper.eq(PointsTransaction::getSourceType, sourceType);
        }
        wrapper.orderByDesc(PointsTransaction::getCreatedAt);

        IPage<PointsTransaction> result = pointsTransactionMapper.selectPage(p, wrapper);
        return Result.ok(result.convert(tx -> {
            PointsTransactionVO vo = new PointsTransactionVO();
            vo.setId(tx.getId());
            vo.setDirection(tx.getDirection());
            vo.setAmount(tx.getAmount());
            vo.setBalanceAfter(tx.getBalanceAfter());
            vo.setSourceType(tx.getSourceType());
            vo.setSourceId(tx.getSourceId());
            vo.setRemark(tx.getRemark());
            vo.setExpireAt(tx.getExpireAt());
            vo.setCreatedAt(tx.getCreatedAt());
            return vo;
        }));
    }

    @PostMapping("/points/grant")
    public Result<Void> grantPoints(@Valid @RequestBody PointsGrantRequest request) {
        Long userId = request.getUserId();
        String sourceId = request.getSourceId();
        String legacyKey = "CAMPAIGN:" + sourceId + ":EARN";
        if (pointsTransactionMapper.exists(new LambdaQueryWrapper<PointsTransaction>()
                .eq(PointsTransaction::getBizKey, legacyKey)
                .eq(PointsTransaction::getUserId, userId))) {
            return Result.ok();
        }
        pointsService.earn(userId, request.getAmount(), "CAMPAIGN", sourceId,
                "GRANT:" + userId + ":" + sourceId,
                request.getRemark() != null ? request.getRemark() : "后台发放积分");
        return Result.ok();
    }
}

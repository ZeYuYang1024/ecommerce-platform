package com.ecommerce.member.controller;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.ecommerce.common.result.Result;
import com.ecommerce.member.dto.response.CheckInStatusVO;
import com.ecommerce.member.dto.response.GrowthTransactionVO;
import com.ecommerce.member.dto.response.MemberProfileVO;
import com.ecommerce.member.dto.response.PointsTransactionVO;
import com.ecommerce.member.service.CheckInService;
import com.ecommerce.member.service.GrowthService;
import com.ecommerce.member.service.MemberProfileQueryService;
import com.ecommerce.member.service.PointsService;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/member")
public class MemberController {

    private final PointsService pointsService;
    private final GrowthService growthService;
    private final MemberProfileQueryService profileQueryService;
    private final CheckInService checkInService;

    public MemberController(PointsService pointsService, GrowthService growthService,
                           MemberProfileQueryService profileQueryService, CheckInService checkInService) {
        this.pointsService = pointsService;
        this.growthService = growthService;
        this.profileQueryService = profileQueryService;
        this.checkInService = checkInService;
    }

    @GetMapping("/profile")
    public Result<MemberProfileVO> profile(@RequestHeader("X-User-Id") Long userId) {
        return Result.ok(profileQueryService.profile(userId));
    }

    @GetMapping("/points/transactions")
    public Result<IPage<PointsTransactionVO>> pointsTransactions(
            @RequestHeader("X-User-Id") Long userId,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return Result.ok(pointsService.getTransactions(userId, page, size));
    }

    @GetMapping("/growth/transactions")
    public Result<IPage<GrowthTransactionVO>> growthTransactions(
            @RequestHeader("X-User-Id") Long userId,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return Result.ok(growthService.getTransactions(userId, page, size));
    }

    @PostMapping("/check-in")
    public Result<CheckInStatusVO> checkIn(@RequestHeader("X-User-Id") Long userId) {
        return Result.ok(checkInService.checkIn(userId));
    }

    @GetMapping("/check-in/status")
    public Result<CheckInStatusVO> checkInStatus(@RequestHeader("X-User-Id") Long userId) {
        return Result.ok(checkInService.getStatus(userId));
    }
}

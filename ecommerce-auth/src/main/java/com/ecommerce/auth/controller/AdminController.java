package com.ecommerce.auth.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ecommerce.auth.client.MerchantStatsClient;
import com.ecommerce.auth.client.ProductStatsClient;
import com.ecommerce.auth.dto.response.DashboardStatsVO;
import com.ecommerce.auth.dto.response.UserVO;
import com.ecommerce.auth.mapper.UserMapper;
import com.ecommerce.auth.service.impl.MerchantAccountProvisioningService;
import com.ecommerce.common.dto.CreateMerchantAccountRequest;
import com.ecommerce.common.dto.MerchantAccountVO;
import com.ecommerce.common.result.Result;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;

import java.util.stream.Collectors;

@RestController
@RequestMapping("/api/v1/admin")
public class AdminController {

    private final UserMapper userMapper;
    private final MerchantAccountProvisioningService provisioningService;
    private final MerchantStatsClient merchantStatsClient;
    private final ProductStatsClient productStatsClient;

    public AdminController(UserMapper userMapper,
                           MerchantAccountProvisioningService provisioningService,
                           MerchantStatsClient merchantStatsClient,
                           ProductStatsClient productStatsClient) {
        this.userMapper = userMapper;
        this.provisioningService = provisioningService;
        this.merchantStatsClient = merchantStatsClient;
        this.productStatsClient = productStatsClient;
    }

    @GetMapping("/users")
    public Result<Page<UserVO>> users(
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "10") int size) {
        Page<com.ecommerce.auth.entity.User> pageReq = new Page<>(page, size);
        userMapper.selectPage(pageReq, new LambdaQueryWrapper<>());
        return Result.ok(new Page<UserVO>(pageReq.getCurrent(), pageReq.getSize(), pageReq.getTotal()).setRecords(
            pageReq.getRecords().stream()
                .map(u -> {
                    UserVO vo = new UserVO();
                    vo.setId(u.getId());
                    vo.setUsername(u.getUsername());
                    vo.setPhone(u.getPhone());
                    vo.setAvatar(u.getAvatar());
                    vo.setCreatedAt(u.getCreatedAt());
                    return vo;
                })
                .collect(Collectors.toList())
        ));
    }

    @GetMapping("/dashboard/stats")
    public Result<DashboardStatsVO> dashboardStats() {
        DashboardStatsVO stats = new DashboardStatsVO();
        try {
            stats.setUserCount(userMapper.selectCount(new LambdaQueryWrapper<>()));
        } catch (Exception ignored) {}

        try {
            var res = merchantStatsClient.stats();
            if (res != null && res.getCode() == 200 && res.getData() != null) {
                stats.setMerchantCount(res.getData().getMerchantCount());
                stats.setPendingAuditCount(res.getData().getPendingAuditCount());
            }
        } catch (Exception ignored) {}

        try {
            var res = productStatsClient.stats();
            if (res != null && res.getCode() == 200 && res.getData() != null) {
                stats.setProductCount(res.getData().getProductCount());
            }
        } catch (Exception ignored) {}

        return Result.ok(stats);
    }

    @PostMapping("/merchant-account")
    public Result<MerchantAccountVO> createMerchantAccount(@Valid @RequestBody CreateMerchantAccountRequest request) {
        return Result.ok(provisioningService.provision(request.getMerchantId()));
    }
}

package com.ecommerce.auth.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ecommerce.auth.client.MerchantStatsClient;
import com.ecommerce.auth.client.ProductStatsClient;
import com.ecommerce.auth.common.AuthErrorCode;
import com.ecommerce.common.dto.CreateMerchantAccountRequest;
import com.ecommerce.auth.dto.response.DashboardStatsVO;
import com.ecommerce.common.dto.MerchantAccountVO;
import com.ecommerce.auth.dto.response.UserVO;
import com.ecommerce.auth.entity.AdminUser;
import com.ecommerce.auth.entity.AdminUserRole;
import com.ecommerce.auth.entity.Role;
import com.ecommerce.auth.mapper.AdminUserRoleMapper;
import com.ecommerce.auth.mapper.AdminUserMapper;
import com.ecommerce.auth.mapper.RoleMapper;
import com.ecommerce.auth.mapper.UserMapper;
import com.ecommerce.common.result.BusinessException;
import com.ecommerce.common.result.Result;
import com.ecommerce.common.util.SnowflakeUtils;
import jakarta.validation.Valid;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.DigestUtils;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/api/v1/admin")
public class AdminController {

    private final UserMapper userMapper;
    private final AdminUserMapper adminUserMapper;
    private final AdminUserRoleMapper adminUserRoleMapper;
    private final RoleMapper roleMapper;
    private final MerchantStatsClient merchantStatsClient;
    private final ProductStatsClient productStatsClient;

    public AdminController(UserMapper userMapper,
                           AdminUserMapper adminUserMapper,
                           AdminUserRoleMapper adminUserRoleMapper,
                           RoleMapper roleMapper,
                           MerchantStatsClient merchantStatsClient,
                           ProductStatsClient productStatsClient) {
        this.userMapper = userMapper;
        this.adminUserMapper = adminUserMapper;
        this.adminUserRoleMapper = adminUserRoleMapper;
        this.roleMapper = roleMapper;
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
    @Transactional
    public Result<MerchantAccountVO> createMerchantAccount(@Valid @RequestBody CreateMerchantAccountRequest request) {
        Long merchantId = request.getMerchantId();
        String username = "m_" + merchantId;
        String password = DigestUtils.md5DigestAsHex(("merchant_" + merchantId).getBytes(StandardCharsets.UTF_8));

        AdminUser existing = adminUserMapper.selectOne(
                new LambdaQueryWrapper<AdminUser>().eq(AdminUser::getMerchantId, merchantId));
        Role merchantRole = roleMapper.selectOne(new LambdaQueryWrapper<Role>().eq(Role::getCode, "merchant"));
        if (merchantRole == null) {
            throw new BusinessException(AuthErrorCode.ROLE_NOT_FOUND);
        }
        if (existing != null) {
            assignRoleIfMissing(existing.getId(), merchantRole.getId());
            MerchantAccountVO vo = new MerchantAccountVO();
            vo.setUsername(existing.getUsername());
            vo.setCreated(false);
            return Result.ok(vo);
        }

        AdminUser admin = new AdminUser();
        admin.setId(SnowflakeUtils.nextId());
        admin.setUsername(username);
        admin.setPassword(password);
        admin.setType("merchant");
        admin.setMerchantId(merchantId);
        admin.setStatus(1);
        adminUserMapper.insert(admin);
        assignRoleIfMissing(admin.getId(), merchantRole.getId());

        MerchantAccountVO vo = new MerchantAccountVO();
        vo.setUsername(username);
        vo.setCreated(true);
        return Result.ok(vo);
    }

    private void assignRoleIfMissing(Long adminUserId, Long roleId) {
        AdminUserRole existing = adminUserRoleMapper.selectOne(new LambdaQueryWrapper<AdminUserRole>()
                .eq(AdminUserRole::getAdminUserId, adminUserId)
                .eq(AdminUserRole::getRoleId, roleId));
        if (existing != null) {
            return;
        }

        adminUserRoleMapper.hardDeleteByUserAndRole(adminUserId, roleId);
        AdminUserRole link = new AdminUserRole();
        link.setId(SnowflakeUtils.nextId());
        link.setAdminUserId(adminUserId);
        link.setRoleId(roleId);
        adminUserRoleMapper.insert(link);
    }
}

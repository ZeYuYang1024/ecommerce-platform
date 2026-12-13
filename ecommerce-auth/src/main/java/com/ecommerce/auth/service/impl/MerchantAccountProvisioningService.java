package com.ecommerce.auth.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ecommerce.auth.common.AuthErrorCode;
import com.ecommerce.auth.entity.AdminUser;
import com.ecommerce.auth.entity.Role;
import com.ecommerce.auth.mapper.AdminUserMapper;
import com.ecommerce.auth.mapper.AdminUserRoleMapper;
import com.ecommerce.auth.mapper.RoleMapper;
import com.ecommerce.common.dto.MerchantAccountVO;
import com.ecommerce.common.result.BusinessException;
import com.ecommerce.common.util.SnowflakeUtils;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.DigestUtils;

import java.nio.charset.StandardCharsets;

@Service
public class MerchantAccountProvisioningService {

    private final AdminUserMapper adminUserMapper;
    private final AdminUserRoleMapper adminUserRoleMapper;
    private final RoleMapper roleMapper;

    public MerchantAccountProvisioningService(AdminUserMapper adminUserMapper,
                                              AdminUserRoleMapper adminUserRoleMapper,
                                              RoleMapper roleMapper) {
        this.adminUserMapper = adminUserMapper;
        this.adminUserRoleMapper = adminUserRoleMapper;
        this.roleMapper = roleMapper;
    }

    @Transactional
    public MerchantAccountVO provision(Long merchantId) {
        return provision(merchantId, true);
    }

    @Transactional
    public void provisionFromApproval(Long merchantId) {
        provision(merchantId, false);
    }

    private MerchantAccountVO provision(Long merchantId, boolean restoreRevokedBinding) {
        Role merchantRole = roleMapper.selectOne(new LambdaQueryWrapper<Role>().eq(Role::getCode, "merchant"));
        if (merchantRole == null) {
            throw new BusinessException(AuthErrorCode.ROLE_NOT_FOUND);
        }

        AdminUser existing = adminUserMapper.selectOne(
                new LambdaQueryWrapper<AdminUser>().eq(AdminUser::getMerchantId, merchantId));
        if (existing != null) {
            return bindMerchantRole(existing, merchantRole, false, restoreRevokedBinding);
        }

        AdminUser admin = new AdminUser();
        admin.setId(SnowflakeUtils.nextId());
        admin.setUsername("m_" + merchantId);
        admin.setPassword(DigestUtils.md5DigestAsHex(("merchant_" + merchantId).getBytes(StandardCharsets.UTF_8)));
        admin.setType("merchant");
        admin.setMerchantId(merchantId);
        admin.setStatus(1);

        try {
            adminUserMapper.insert(admin);
        } catch (DuplicateKeyException duplicate) {
            // A locking read sees the concurrent insert even after the initial snapshot read.
            AdminUser concurrent = adminUserMapper.selectOne(new LambdaQueryWrapper<AdminUser>()
                    .eq(AdminUser::getUsername, admin.getUsername())
                    .eq(AdminUser::getMerchantId, merchantId)
                    .last("FOR SHARE"));
            if (concurrent == null) {
                throw duplicate;
            }
            return bindMerchantRole(concurrent, merchantRole, false, restoreRevokedBinding);
        }
        return bindMerchantRole(admin, merchantRole, true, restoreRevokedBinding);
    }

    private MerchantAccountVO bindMerchantRole(AdminUser admin, Role merchantRole, boolean created,
                                               boolean restoreRevokedBinding) {
        adminUserRoleMapper.bindMerchantRole(SnowflakeUtils.nextId(), admin.getId(), merchantRole.getId(),
                restoreRevokedBinding);
        MerchantAccountVO account = new MerchantAccountVO();
        account.setUsername(admin.getUsername());
        account.setCreated(created);
        return account;
    }
}

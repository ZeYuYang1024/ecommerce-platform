package com.ecommerce.auth.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ecommerce.auth.client.MerchantStatsClient;
import com.ecommerce.auth.client.ProductStatsClient;
import com.ecommerce.auth.common.AuthErrorCode;
import com.ecommerce.auth.entity.AdminUser;
import com.ecommerce.auth.entity.AdminUserRole;
import com.ecommerce.auth.entity.Role;
import com.ecommerce.auth.mapper.AdminUserMapper;
import com.ecommerce.auth.mapper.AdminUserRoleMapper;
import com.ecommerce.auth.mapper.RoleMapper;
import com.ecommerce.auth.mapper.UserMapper;
import com.ecommerce.common.dto.CreateMerchantAccountRequest;
import com.ecommerce.common.result.BusinessException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AdminControllerTest {

    @Mock private UserMapper userMapper;
    @Mock private AdminUserMapper adminUserMapper;
    @Mock private AdminUserRoleMapper adminUserRoleMapper;
    @Mock private RoleMapper roleMapper;
    @Mock private MerchantStatsClient merchantStatsClient;
    @Mock private ProductStatsClient productStatsClient;

    private AdminController controller;
    private Role merchantRole;

    @BeforeEach
    void setUp() {
        controller = new AdminController(userMapper, adminUserMapper, adminUserRoleMapper, roleMapper,
                merchantStatsClient, productStatsClient);
        merchantRole = new Role();
        merchantRole.setId(3L);
        merchantRole.setCode("merchant");
    }

    @Test
    void createMerchantAccountAssignsMerchantRole() {
        when(adminUserMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(null);
        when(roleMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(merchantRole);
        when(adminUserRoleMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(null);

        controller.createMerchantAccount(request(2001L));

        ArgumentCaptor<AdminUser> adminCaptor = ArgumentCaptor.forClass(AdminUser.class);
        verify(adminUserMapper).insert(adminCaptor.capture());
        ArgumentCaptor<AdminUserRole> roleLinkCaptor = ArgumentCaptor.forClass(AdminUserRole.class);
        verify(adminUserRoleMapper).insert(roleLinkCaptor.capture());
        assertThat(roleLinkCaptor.getValue().getAdminUserId()).isEqualTo(adminCaptor.getValue().getId());
        assertThat(roleLinkCaptor.getValue().getRoleId()).isEqualTo(merchantRole.getId());
    }

    @Test
    void createMerchantAccountRepairsMissingRoleOnExistingAccount() {
        AdminUser existing = new AdminUser();
        existing.setId(42L);
        existing.setUsername("m_2001");
        when(adminUserMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(existing);
        when(roleMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(merchantRole);
        when(adminUserRoleMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(null);

        controller.createMerchantAccount(request(2001L));

        ArgumentCaptor<AdminUserRole> roleLinkCaptor = ArgumentCaptor.forClass(AdminUserRole.class);
        verify(adminUserRoleMapper).insert(roleLinkCaptor.capture());
        assertThat(roleLinkCaptor.getValue().getAdminUserId()).isEqualTo(42L);
        verify(adminUserMapper, never()).insert(any(AdminUser.class));
    }

    @Test
    void createMerchantAccountFailsWithoutMerchantRole() {
        when(adminUserMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(null);
        when(roleMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(null);

        assertThatThrownBy(() -> controller.createMerchantAccount(request(2001L)))
                .isInstanceOf(BusinessException.class)
                .extracting(error -> ((BusinessException) error).getErrorCode().getCode())
                .isEqualTo(AuthErrorCode.ROLE_NOT_FOUND.getCode());
        verify(adminUserMapper, never()).insert(any(AdminUser.class));
    }

    private CreateMerchantAccountRequest request(Long merchantId) {
        CreateMerchantAccountRequest request = new CreateMerchantAccountRequest();
        request.setMerchantId(merchantId);
        return request;
    }
}

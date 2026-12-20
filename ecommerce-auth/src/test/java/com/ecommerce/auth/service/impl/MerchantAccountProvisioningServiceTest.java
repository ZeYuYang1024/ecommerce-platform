package com.ecommerce.auth.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ecommerce.auth.common.AuthErrorCode;
import com.ecommerce.auth.entity.AdminUser;
import com.ecommerce.auth.entity.Role;
import com.ecommerce.auth.mapper.AdminUserMapper;
import com.ecommerce.auth.mapper.AdminUserRoleMapper;
import com.ecommerce.auth.mapper.RoleMapper;
import com.ecommerce.common.result.BusinessException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class MerchantAccountProvisioningServiceTest {

    private static final long MERCHANT_ID = 2001L;
    private static final long ROLE_ID = 3L;

    @Mock private AdminUserMapper adminUserMapper;
    @Mock private AdminUserRoleMapper adminUserRoleMapper;
    @Mock private RoleMapper roleMapper;
    @InjectMocks private MerchantAccountProvisioningService provisioningService;

    @Test
    void createsAccountAndBindsMerchantRole() {
        stubMerchantRole();

        var account = provisioningService.provision(MERCHANT_ID);

        assertThat(account.isCreated()).isTrue();
        assertThat(account.getUsername()).isEqualTo("m_2001");
        var writes = inOrder(adminUserMapper, adminUserRoleMapper);
        var adminCaptor = ArgumentCaptor.forClass(AdminUser.class);
        writes.verify(adminUserMapper).insert(adminCaptor.capture());
        AdminUser admin = adminCaptor.getValue();
        assertThat(admin.getId()).isPositive();
        assertThat(admin.getUsername()).isEqualTo(account.getUsername());
        assertThat(admin.getPassword()).isEqualTo("a082f76d23425161a140c22d77a3576d");
        assertThat(admin.getType()).isEqualTo("merchant");
        assertThat(admin.getMerchantId()).isEqualTo(MERCHANT_ID);
        assertThat(admin.getStatus()).isEqualTo(1);
        writes.verify(adminUserRoleMapper).bindMerchantRole(anyLong(), eq(admin.getId()), eq(ROLE_ID), eq(true));
    }

    @Test
    void repairsExistingAccountOnRepeatedProvisioningAndPreservesCredentials() {
        stubMerchantRole();
        AdminUser existing = merchantAdmin("custom_username");
        existing.setPassword("custom_password_hash");
        existing.setStatus(0);
        when(adminUserMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(existing);

        var first = provisioningService.provision(MERCHANT_ID);
        var replay = provisioningService.provision(MERCHANT_ID);

        assertThat(first.getUsername()).isEqualTo("custom_username");
        assertThat(first.isCreated()).isFalse();
        assertThat(replay).isEqualTo(first);
        assertThat(existing.getPassword()).isEqualTo("custom_password_hash");
        assertThat(existing.getStatus()).isZero();
        verify(adminUserMapper, times(2)).selectOne(any(LambdaQueryWrapper.class));
        verifyNoMoreInteractions(adminUserMapper);
        verify(adminUserRoleMapper, times(2)).bindMerchantRole(anyLong(), eq(existing.getId()), eq(ROLE_ID), eq(true));
    }

    @Test
    void bindsAccountCreatedByConcurrentProvisioning() {
        stubMerchantRole();
        AdminUser concurrent = merchantAdmin("m_2001");
        when(adminUserMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(null, concurrent);
        when(adminUserMapper.insert(any(AdminUser.class))).thenThrow(new DuplicateKeyException("username"));

        var account = provisioningService.provision(MERCHANT_ID);

        assertThat(account.getUsername()).isEqualTo(concurrent.getUsername());
        assertThat(account.isCreated()).isFalse();
        verify(adminUserRoleMapper).bindMerchantRole(anyLong(), eq(concurrent.getId()), eq(ROLE_ID), eq(true));
    }

    @Test
    void propagatesDuplicateKeyWhenNoMatchingAccountExists() {
        stubMerchantRole();
        DuplicateKeyException duplicate = new DuplicateKeyException("username");
        when(adminUserMapper.insert(any(AdminUser.class))).thenThrow(duplicate);

        assertThatThrownBy(() -> provisioningService.provision(MERCHANT_ID)).isSameAs(duplicate);
        verifyNoInteractions(adminUserRoleMapper);
    }

    @Test
    void failsBeforeAccountWritesWhenMerchantRoleIsMissing() {
        assertThatThrownBy(() -> provisioningService.provision(MERCHANT_ID))
                .isInstanceOfSatisfying(BusinessException.class,
                        error -> assertThat(error.getErrorCode()).isEqualTo(AuthErrorCode.ROLE_NOT_FOUND));

        verifyNoInteractions(adminUserMapper, adminUserRoleMapper);
    }

    @Test
    void propagatesRoleBindingFailureForTransactionRollback() {
        stubMerchantRole();
        var failure = new DataIntegrityViolationException("role binding failed");
        when(adminUserRoleMapper.bindMerchantRole(anyLong(), anyLong(), eq(ROLE_ID), eq(true))).thenThrow(failure);

        assertThatThrownBy(() -> provisioningService.provision(MERCHANT_ID)).isSameAs(failure);
        verify(adminUserMapper).insert(any(AdminUser.class));
    }

    private void stubMerchantRole() {
        Role merchantRole = new Role();
        merchantRole.setId(ROLE_ID);
        merchantRole.setCode("merchant");
        when(roleMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(merchantRole);
    }

    private AdminUser merchantAdmin(String username) {
        AdminUser admin = new AdminUser();
        admin.setId(42L);
        admin.setMerchantId(MERCHANT_ID);
        admin.setUsername(username);
        return admin;
    }
}

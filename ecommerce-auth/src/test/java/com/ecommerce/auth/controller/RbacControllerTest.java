package com.ecommerce.auth.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ecommerce.auth.dto.request.AssignRolesRequest;
import com.ecommerce.auth.entity.AdminUserRole;
import com.ecommerce.auth.entity.Role;
import com.ecommerce.auth.entity.RolePermission;
import com.ecommerce.auth.mapper.AdminUserMapper;
import com.ecommerce.auth.mapper.AdminUserRoleMapper;
import com.ecommerce.auth.mapper.PermissionMapper;
import com.ecommerce.auth.mapper.RoleMapper;
import com.ecommerce.auth.mapper.RolePermissionMapper;
import org.junit.jupiter.api.Test;

import java.io.Serializable;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RbacControllerTest {

    private final RoleMapper roleMapper = mock(RoleMapper.class);
    private final PermissionMapper permissionMapper = mock(PermissionMapper.class);
    private final AdminUserRoleMapper adminUserRoleMapper = mock(AdminUserRoleMapper.class);
    private final RolePermissionMapper rolePermissionMapper = mock(RolePermissionMapper.class);
    private final AdminUserMapper adminUserMapper = mock(AdminUserMapper.class);
    private final RbacController controller = new RbacController(roleMapper, permissionMapper,
            adminUserRoleMapper, rolePermissionMapper, adminUserMapper);

    @Test
    void updateRoleShouldPreserveUnchangedPermissionLinks() {
        RolePermission existing = new RolePermission();
        existing.setId(11L);
        existing.setRoleId(7L);
        existing.setPermissionId(5L);
        when(rolePermissionMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(existing));
        Role update = new Role();
        update.setPermissionIds(List.of(5L));

        controller.updateRole(7L, update);

        verify(rolePermissionMapper, never()).deleteById((Serializable) 11L);
        verify(rolePermissionMapper, never()).insert(any(RolePermission.class));
        verify(rolePermissionMapper, never()).hardDeleteByRoleAndPermission(7L, 5L);
    }

    @Test
    void updateRoleShouldClearOldPermissionLinksWhenPermissionListIsNull() {
        RolePermission existing = new RolePermission();
        existing.setId(11L);
        existing.setPermissionId(5L);
        when(rolePermissionMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(existing));
        Role update = new Role();

        controller.updateRole(7L, update);

        verify(rolePermissionMapper).deleteById((Serializable) 11L);
    }

    @Test
    void assignRolesShouldPreserveUnchangedRoleLinks() {
        AdminUserRole existing = new AdminUserRole();
        existing.setId(12L);
        existing.setAdminUserId(9L);
        existing.setRoleId(3L);
        when(adminUserRoleMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(existing));
        AssignRolesRequest request = new AssignRolesRequest();
        request.setRoleIds(List.of(3L));

        controller.assignRoles(9L, request);

        verify(adminUserRoleMapper, never()).deleteById((Serializable) 12L);
        verify(adminUserRoleMapper, never()).insert(any(AdminUserRole.class));
        verify(adminUserRoleMapper, never()).hardDeleteByUserAndRole(9L, 3L);
    }

    @Test
    void assignRolesShouldPurgeOldSoftDeletedLinkBeforeReadding() {
        when(adminUserRoleMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of());
        AssignRolesRequest request = new AssignRolesRequest();
        request.setRoleIds(List.of(3L));

        controller.assignRoles(9L, request);

        verify(adminUserRoleMapper).hardDeleteByUserAndRole(9L, 3L);
        verify(adminUserRoleMapper).insert(any(AdminUserRole.class));
    }
}

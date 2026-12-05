package com.ecommerce.auth.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ecommerce.auth.common.AuthErrorCode;
import com.ecommerce.auth.dto.request.AssignRolesRequest;
import com.ecommerce.auth.dto.response.PermissionVO;
import com.ecommerce.auth.entity.AdminUserRole;
import com.ecommerce.auth.entity.Permission;
import com.ecommerce.auth.entity.Role;
import com.ecommerce.auth.entity.RolePermission;
import com.ecommerce.auth.mapper.AdminUserMapper;
import com.ecommerce.auth.mapper.AdminUserRoleMapper;
import com.ecommerce.auth.mapper.PermissionMapper;
import com.ecommerce.auth.mapper.RoleMapper;
import com.ecommerce.auth.mapper.RolePermissionMapper;
import com.ecommerce.common.result.BusinessException;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.annotation.Transactional;

import java.io.Serializable;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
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
    void createRoleShouldDeduplicatePermissionIdsAndRunTransactionally() throws Exception {
        Role role = new Role();
        role.setPermissionIds(List.of(5L, 5L));

        controller.createRole(role);

        verify(roleMapper).insert(role);
        verify(rolePermissionMapper, times(1)).insert(any(RolePermission.class));
        assertThat(RbacController.class.getMethod("createRole", Role.class)
                .isAnnotationPresent(Transactional.class)).isTrue();
    }

    @Test
    void listPermissionsShouldPreserveIconsInPaginatedResponse() {
        Permission withIcon = permission(1L, 0L);
        withIcon.setIcon("Setting");
        Permission withEmptyIcon = permission(2L, 0L);
        withEmptyIcon.setIcon("");
        Permission withoutIcon = permission(3L, 0L);
        Page<Permission> page = new Page<>(1, 10);
        page.setRecords(List.of(withIcon, withEmptyIcon, withoutIcon));
        when(permissionMapper.selectPage(any(Page.class), any(LambdaQueryWrapper.class))).thenReturn(page);

        Page<?> result = (Page<?>) controller.listPermissions(1, 10).getData();

        assertThat(result.getRecords())
                .extracting(record -> ((PermissionVO) record).getIcon())
                .containsExactly("Setting", "", null);
    }

    @Test
    void createPermissionShouldRejectMissingParent() {
        Permission permission = new Permission();
        permission.setParentId(99L);

        assertThatThrownBy(() -> controller.createPermission(permission))
                .isInstanceOf(BusinessException.class)
                .extracting(error -> ((BusinessException) error).getErrorCode().getCode())
                .isEqualTo(AuthErrorCode.PERMISSION_PARENT_INVALID.getCode());
        verify(permissionMapper, never()).insert(any(Permission.class));
    }

    @Test
    void updatePermissionShouldRejectSelfAsParent() {
        Permission existing = permission(1L, 0L);
        when(permissionMapper.selectById(1L)).thenReturn(existing);
        Permission update = new Permission();
        update.setParentId(1L);

        assertThatThrownBy(() -> controller.updatePermission(1L, update))
                .isInstanceOf(BusinessException.class)
                .extracting(error -> ((BusinessException) error).getErrorCode().getCode())
                .isEqualTo(AuthErrorCode.PERMISSION_PARENT_INVALID.getCode());
        verify(permissionMapper, never()).updateById(any(Permission.class));
    }

    @Test
    void updatePermissionShouldRejectDescendantAsParent() {
        when(permissionMapper.selectById(1L)).thenReturn(permission(1L, 0L));
        when(permissionMapper.selectById(2L)).thenReturn(permission(2L, 1L));
        when(permissionMapper.selectById(3L)).thenReturn(permission(3L, 2L));
        Permission update = new Permission();
        update.setParentId(3L);

        assertThatThrownBy(() -> controller.updatePermission(1L, update))
                .isInstanceOf(BusinessException.class)
                .extracting(error -> ((BusinessException) error).getErrorCode().getCode())
                .isEqualTo(AuthErrorCode.PERMISSION_PARENT_INVALID.getCode());
        verify(permissionMapper, never()).updateById(any(Permission.class));
    }

    @Test
    void deletePermissionShouldRejectPermissionWithChildren() {
        when(permissionMapper.selectCount(any(LambdaQueryWrapper.class))).thenReturn(1L);

        assertThatThrownBy(() -> controller.deletePermission(1L))
                .isInstanceOf(BusinessException.class)
                .extracting(error -> ((BusinessException) error).getErrorCode().getCode())
                .isEqualTo(AuthErrorCode.PERMISSION_HAS_CHILDREN.getCode());
        verify(permissionMapper, never()).deleteById(1L);
    }

    @Test
    void deletePermissionShouldDeleteLeafPermission() {
        when(permissionMapper.selectCount(any(LambdaQueryWrapper.class))).thenReturn(0L);

        controller.deletePermission(1L);

        verify(permissionMapper).deleteById(1L);
    }

    private Permission permission(Long id, Long parentId) {
        Permission permission = new Permission();
        permission.setId(id);
        permission.setParentId(parentId);
        return permission;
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

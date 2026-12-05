package com.ecommerce.auth.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ecommerce.auth.common.AuthErrorCode;
import com.ecommerce.auth.dto.request.AssignRolesRequest;
import com.ecommerce.auth.dto.response.AdminUserVO;
import com.ecommerce.auth.dto.response.PermissionVO;
import com.ecommerce.auth.entity.*;
import com.ecommerce.auth.mapper.*;
import com.ecommerce.common.result.BusinessException;
import com.ecommerce.common.result.Result;
import com.ecommerce.common.util.SnowflakeUtils;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.util.*;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/api/v1/admin")
public class RbacController {

    private final RoleMapper roleMapper;
    private final PermissionMapper permissionMapper;
    private final AdminUserRoleMapper adminUserRoleMapper;
    private final RolePermissionMapper rolePermissionMapper;
    private final AdminUserMapper adminUserMapper;

    public RbacController(RoleMapper roleMapper, PermissionMapper permissionMapper,
                           AdminUserRoleMapper adminUserRoleMapper,
                           RolePermissionMapper rolePermissionMapper,
                           AdminUserMapper adminUserMapper) {
        this.roleMapper = roleMapper;
        this.permissionMapper = permissionMapper;
        this.adminUserRoleMapper = adminUserRoleMapper;
        this.rolePermissionMapper = rolePermissionMapper;
        this.adminUserMapper = adminUserMapper;
    }

    // ==================== 角色管理 ====================

    @GetMapping("/roles")
    public Result<Page<Role>> listRoles(
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "10") int size) {
        IPage<Role> ipage = roleMapper.selectPage(
                new Page<>(page, size),
                new LambdaQueryWrapper<Role>().orderByAsc(Role::getCreatedAt));
        for (Role role : ipage.getRecords()) {
            List<RolePermission> rps = rolePermissionMapper.selectList(
                    new LambdaQueryWrapper<RolePermission>().eq(RolePermission::getRoleId, role.getId()));
            role.setPermissionIds(rps.stream().map(RolePermission::getPermissionId).collect(Collectors.toList()));
        }
        Page<Role> result = new Page<>(page, size);
        result.setTotal(ipage.getTotal());
        result.setRecords(ipage.getRecords());
        return Result.ok(result);
    }

    @PostMapping("/roles")
    @Transactional
    public Result<Role> createRole(@RequestBody Role role) {
        role.setId(SnowflakeUtils.nextId());
        roleMapper.insert(role);
        saveRolePermissions(role);
        return Result.ok(role);
    }

    @PutMapping("/roles/{id}")
    @Transactional
    public Result<Role> updateRole(@PathVariable Long id, @RequestBody Role role) {
        role.setId(id);
        roleMapper.updateById(role);
        syncRolePermissions(role);
        return Result.ok(role);
    }

    private void syncRolePermissions(Role role) {
        List<RolePermission> existing = rolePermissionMapper.selectList(
                new LambdaQueryWrapper<RolePermission>().eq(RolePermission::getRoleId, role.getId()));
        Set<Long> existingIds = existing.stream()
                .map(RolePermission::getPermissionId).collect(Collectors.toSet());
        Set<Long> desiredIds = role.getPermissionIds() == null
                ? Collections.emptySet() : new HashSet<>(role.getPermissionIds());

        for (RolePermission link : existing) {
            if (!desiredIds.contains(link.getPermissionId())) {
                rolePermissionMapper.deleteById(link.getId());
            }
        }
        for (Long permissionId : desiredIds) {
            if (!existingIds.contains(permissionId)) {
                // Remove a previously soft-deleted row that still occupies the unique key.
                rolePermissionMapper.hardDeleteByRoleAndPermission(role.getId(), permissionId);
                RolePermission link = new RolePermission();
                link.setId(SnowflakeUtils.nextId());
                link.setRoleId(role.getId());
                link.setPermissionId(permissionId);
                rolePermissionMapper.insert(link);
            }
        }
    }

    @DeleteMapping("/roles/{id}")
    public Result<Void> deleteRole(@PathVariable Long id) {
        rolePermissionMapper.delete(
                new LambdaQueryWrapper<RolePermission>().eq(RolePermission::getRoleId, id));
        adminUserRoleMapper.delete(
                new LambdaQueryWrapper<AdminUserRole>().eq(AdminUserRole::getRoleId, id));
        roleMapper.deleteById(id);
        return Result.ok();
    }

    private void saveRolePermissions(Role role) {
        if (role.getPermissionIds() != null) {
            for (Long permId : new HashSet<>(role.getPermissionIds())) {
                RolePermission rp = new RolePermission();
                rp.setId(SnowflakeUtils.nextId());
                rp.setRoleId(role.getId());
                rp.setPermissionId(permId);
                rolePermissionMapper.insert(rp);
            }
        }
    }

    // ==================== 权限管理 ====================

    @GetMapping("/permissions")
    public Result<?> listPermissions(
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        if (page != null && size != null) {
            IPage<Permission> ipage = permissionMapper.selectPage(
                    new Page<>(page, size),
                    new LambdaQueryWrapper<Permission>().orderByAsc(Permission::getSort));
            Page<PermissionVO> result = new Page<>(page, size);
            result.setTotal(ipage.getTotal());
            result.setRecords(ipage.getRecords().stream().map(p -> {
                PermissionVO vo = new PermissionVO();
                vo.setId(p.getId());
                vo.setName(p.getName());
                vo.setCode(p.getCode());
                vo.setType(p.getType());
                vo.setPath(p.getPath());
                vo.setIcon(p.getIcon());
                vo.setParentId(p.getParentId());
                vo.setSort(p.getSort());
                return vo;
            }).collect(Collectors.toList()));
            return Result.ok(result);
        }
        List<Permission> all = permissionMapper.selectList(
                new LambdaQueryWrapper<Permission>().orderByAsc(Permission::getSort));
        return Result.ok(buildPermTree(all));
    }

    @PostMapping("/permissions")
    public Result<Permission> createPermission(@RequestBody Permission perm) {
        perm.setId(SnowflakeUtils.nextId());
        validatePermissionParent(null, perm.getParentId());
        permissionMapper.insert(perm);
        return Result.ok(perm);
    }

    @PutMapping("/permissions/{id}")
    public Result<Permission> updatePermission(@PathVariable Long id, @RequestBody Permission perm) {
        Permission existing = permissionMapper.selectById(id);
        if (existing == null) {
            throw new BusinessException(AuthErrorCode.PERMISSION_NOT_FOUND);
        }
        Long parentId = perm.getParentId() == null ? existing.getParentId() : perm.getParentId();
        validatePermissionParent(id, parentId);
        perm.setId(id);
        perm.setParentId(parentId);
        permissionMapper.updateById(perm);
        return Result.ok(perm);
    }

    private void validatePermissionParent(Long permissionId, Long parentId) {
        if (parentId == null || parentId == 0) {
            return;
        }
        if (parentId < 0) {
            throw new BusinessException(AuthErrorCode.PERMISSION_PARENT_INVALID);
        }

        Set<Long> visited = new HashSet<>();
        Long ancestorId = parentId;
        while (ancestorId != null && ancestorId > 0) {
            if ((permissionId != null && permissionId.equals(ancestorId)) || !visited.add(ancestorId)) {
                throw new BusinessException(AuthErrorCode.PERMISSION_PARENT_INVALID);
            }
            Permission ancestor = permissionMapper.selectById(ancestorId);
            if (ancestor == null) {
                throw new BusinessException(AuthErrorCode.PERMISSION_PARENT_INVALID);
            }
            ancestorId = ancestor.getParentId();
        }
        if (ancestorId != null && ancestorId < 0) {
            throw new BusinessException(AuthErrorCode.PERMISSION_PARENT_INVALID);
        }
    }

    @DeleteMapping("/permissions/{id}")
    public Result<Void> deletePermission(@PathVariable Long id) {
        long childCount = permissionMapper.selectCount(
                new LambdaQueryWrapper<Permission>().eq(Permission::getParentId, id));
        if (childCount > 0) {
            throw new BusinessException(AuthErrorCode.PERMISSION_HAS_CHILDREN);
        }
        permissionMapper.deleteById(id);
        return Result.ok();
    }

    private List<Permission> buildPermTree(List<Permission> all) {
        Map<Long, Permission> map = new HashMap<>();
        List<Permission> roots = new ArrayList<>();
        for (Permission p : all) {
            map.put(p.getId(), p);
            p.setChildren(new ArrayList<>());
        }
        for (Permission p : all) {
            if (p.getParentId() != null && p.getParentId() > 0 && map.containsKey(p.getParentId())) {
                map.get(p.getParentId()).getChildren().add(p);
            } else {
                roots.add(p);
            }
        }
        return roots;
    }

    // ==================== 管理员角色分配 ====================

    @GetMapping("/users/{adminUserId}/roles")
    public Result<List<Long>> getUserRoles(@PathVariable Long adminUserId) {
        List<AdminUserRole> list = adminUserRoleMapper.selectList(
                new LambdaQueryWrapper<AdminUserRole>().eq(AdminUserRole::getAdminUserId, adminUserId));
        return Result.ok(list.stream().map(AdminUserRole::getRoleId).collect(Collectors.toList()));
    }

    @PutMapping("/users/{adminUserId}/roles")
    @Transactional
    public Result<Void> assignRoles(@PathVariable Long adminUserId, @RequestBody AssignRolesRequest body) {
        List<Long> roleIds = body.getRoleIds();
        List<AdminUserRole> existing = adminUserRoleMapper.selectList(
                new LambdaQueryWrapper<AdminUserRole>().eq(AdminUserRole::getAdminUserId, adminUserId));
        Set<Long> existingIds = existing.stream()
                .map(AdminUserRole::getRoleId).collect(Collectors.toSet());
        Set<Long> desiredIds = roleIds == null
                ? Collections.emptySet() : new HashSet<>(roleIds);

        for (AdminUserRole link : existing) {
            if (!desiredIds.contains(link.getRoleId())) {
                adminUserRoleMapper.deleteById(link.getId());
            }
        }
        for (Long roleId : desiredIds) {
            if (!existingIds.contains(roleId)) {
                // Remove a previously soft-deleted row that still occupies the unique key.
                adminUserRoleMapper.hardDeleteByUserAndRole(adminUserId, roleId);
                AdminUserRole link = new AdminUserRole();
                link.setId(SnowflakeUtils.nextId());
                link.setAdminUserId(adminUserId);
                link.setRoleId(roleId);
                adminUserRoleMapper.insert(link);
            }
        }
        return Result.ok();
    }

    // ==================== 管理员列表（含角色） ====================

    @GetMapping("/admin-users")
    public Result<List<AdminUserVO>> listAdminUsers() {
        List<AdminUser> admins = adminUserMapper.selectList(new LambdaQueryWrapper<>());
        List<AdminUserVO> result = new ArrayList<>();
        for (AdminUser admin : admins) {
            AdminUserVO vo = new AdminUserVO();
            vo.setId(admin.getId());
            vo.setUsername(admin.getUsername());
            vo.setType(admin.getType());
            vo.setStatus(admin.getStatus());
            List<AdminUserRole> roles = adminUserRoleMapper.selectList(
                    new LambdaQueryWrapper<AdminUserRole>().eq(AdminUserRole::getAdminUserId, admin.getId()));
            vo.setRoleIds(roles.stream().map(AdminUserRole::getRoleId).collect(Collectors.toList()));
            result.add(vo);
        }
        return Result.ok(result);
    }
}

package com.ecommerce.auth.service.impl;

import com.ecommerce.auth.common.AuthErrorCode;
import com.ecommerce.auth.dto.request.LoginRequest;
import com.ecommerce.auth.dto.request.RegisterRequest;
import com.ecommerce.auth.dto.response.LoginResponse;
import com.ecommerce.auth.dto.response.UserVO;
import com.ecommerce.auth.entity.AdminUser;
import com.ecommerce.auth.entity.AdminUserRole;
import com.ecommerce.auth.entity.Permission;
import com.ecommerce.auth.entity.RolePermission;
import com.ecommerce.auth.mapper.AdminUserRoleMapper;
import com.ecommerce.auth.entity.User;
import com.ecommerce.auth.mapper.AdminUserMapper;
import com.ecommerce.auth.mapper.PermissionMapper;
import com.ecommerce.auth.mapper.RolePermissionMapper;
import com.ecommerce.auth.mapper.UserMapper;
import com.ecommerce.auth.service.AuthService;
import com.ecommerce.common.result.BusinessException;
import com.ecommerce.common.util.JwtUtils;
import com.ecommerce.common.util.SnowflakeUtils;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import org.springframework.stereotype.Service;
import org.springframework.util.DigestUtils;

import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

@Service
public class AuthServiceImpl implements AuthService {

    private final UserMapper userMapper;
    private final AdminUserMapper adminUserMapper;
    private final AdminUserRoleMapper adminUserRoleMapper;
    private final RolePermissionMapper rolePermissionMapper;
    private final PermissionMapper permissionMapper;

    public AuthServiceImpl(UserMapper userMapper, AdminUserMapper adminUserMapper,
                           AdminUserRoleMapper adminUserRoleMapper, RolePermissionMapper rolePermissionMapper,
                           PermissionMapper permissionMapper) {
        this.userMapper = userMapper;
        this.adminUserMapper = adminUserMapper;
        this.adminUserRoleMapper = adminUserRoleMapper;
        this.rolePermissionMapper = rolePermissionMapper;
        this.permissionMapper = permissionMapper;
    }

    @Override
    public LoginResponse register(RegisterRequest request) {
        boolean exists = userMapper.exists(
                new LambdaQueryWrapper<User>().eq(User::getUsername, request.getUsername()));
        if (exists) {
            throw new BusinessException(AuthErrorCode.USERNAME_DUPLICATE);
        }

        User user = new User();
        user.setId(SnowflakeUtils.nextId());
        user.setUsername(request.getUsername());
        user.setPassword(DigestUtils.md5DigestAsHex(request.getPassword().getBytes(StandardCharsets.UTF_8)));
        user.setPhone(normalizePhone(request.getPhone()));
        userMapper.insert(user);

        String token = JwtUtils.generate(user.getId(), user.getUsername(), "user", "user");
        return LoginResponse.of(token, user.getId(), user.getUsername(), "user");
    }

    @Override
    public LoginResponse login(LoginRequest request) {
        User user = userMapper.selectOne(
                new LambdaQueryWrapper<User>().eq(User::getUsername, request.getUsername()));
        if (user == null) {
            throw new BusinessException(AuthErrorCode.USER_NOT_FOUND);
        }
        String encrypted = DigestUtils.md5DigestAsHex(request.getPassword().getBytes(StandardCharsets.UTF_8));
        if (!encrypted.equals(user.getPassword())) {
            throw new BusinessException(AuthErrorCode.PASSWORD_ERROR);
        }
        if (user.getStatus() != null && user.getStatus() == 0) {
            throw new BusinessException(AuthErrorCode.USER_FORBIDDEN);
        }

        String token = JwtUtils.generate(user.getId(), user.getUsername(), "user", "user");
        return LoginResponse.of(token, user.getId(), user.getUsername(), "user");
    }

    @Override
    public LoginResponse adminLogin(LoginRequest request) {
        AdminUser admin = adminUserMapper.selectOne(
                new LambdaQueryWrapper<AdminUser>().eq(AdminUser::getUsername, request.getUsername()));
        if (admin == null) {
            throw new BusinessException(AuthErrorCode.ADMIN_NOT_FOUND);
        }
        String encrypted = DigestUtils.md5DigestAsHex(request.getPassword().getBytes(StandardCharsets.UTF_8));
        if (!encrypted.equals(admin.getPassword())) {
            throw new BusinessException(AuthErrorCode.ADMIN_PASSWORD_ERROR);
        }
        if (admin.getStatus() != null && admin.getStatus() == 0) {
            throw new BusinessException(AuthErrorCode.ADMIN_FORBIDDEN);
        }

        String adminType = admin.getType() != null ? admin.getType() : "super_admin";
        Set<String> permissionCodes = getAdminPermissionCodes(admin.getId());
        if ("merchant".equals(adminType) && permissionCodes.isEmpty()) {
            throw new BusinessException(AuthErrorCode.MERCHANT_PERMISSIONS_MISSING);
        }
        String token = JwtUtils.generateWithPermissions(admin.getId(), admin.getUsername(), "admin", adminType,
                admin.getMerchantId(), permissionCodes);
        return LoginResponse.of(token, admin.getId(), admin.getUsername(), adminType, admin.getMerchantId());
    }

    private Set<String> getAdminPermissionCodes(Long adminUserId) {
        List<AdminUserRole> assignedRoles = adminUserRoleMapper.selectList(
                new LambdaQueryWrapper<AdminUserRole>().eq(AdminUserRole::getAdminUserId, adminUserId));
        if (assignedRoles.isEmpty()) {
            return Collections.emptySet();
        }

        List<Long> roleIds = assignedRoles.stream().map(AdminUserRole::getRoleId).distinct().toList();
        List<RolePermission> rolePermissions = rolePermissionMapper.selectList(
                new LambdaQueryWrapper<RolePermission>().in(RolePermission::getRoleId, roleIds));
        if (rolePermissions.isEmpty()) {
            return Collections.emptySet();
        }

        List<Long> permissionIds = rolePermissions.stream().map(RolePermission::getPermissionId).distinct().toList();
        return permissionMapper.selectList(
                        new LambdaQueryWrapper<Permission>().in(Permission::getId, permissionIds))
                .stream()
                .map(Permission::getCode)
                .filter(code -> code != null && !code.isBlank())
                .collect(Collectors.toUnmodifiableSet());
    }

    @Override
    public Long validateToken(String token) {
        if (token.startsWith("Bearer ")) {
            token = token.substring(7);
        }
        try {
            return JwtUtils.getUserId(token);
        } catch (Exception e) {
            throw new BusinessException(AuthErrorCode.TOKEN_INVALID);
        }
    }

    @Override
    public UserVO getProfile(Long userId) {
        User user = userMapper.selectById(userId);
        if (user == null) {
            throw new BusinessException(AuthErrorCode.USER_NOT_FOUND);
        }
        UserVO vo = new UserVO();
        vo.setId(user.getId());
        vo.setUsername(user.getUsername());
        // 兼容旧版解绑时写入空字符串的账号。
        vo.setPhone(normalizePhone(user.getPhone()));
        vo.setAvatar(user.getAvatar());
        vo.setCreatedAt(user.getCreatedAt());
        return vo;
    }

    @Override
    public UserVO updateProfile(Long userId, String phone, String avatar) {
        if (phone != null || avatar != null) {
            var update = new LambdaUpdateWrapper<User>().eq(User::getId, userId);
            if (phone != null) {
                update.set(User::getPhone, normalizePhone(phone));
            }
            if (avatar != null) {
                update.set(User::getAvatar, avatar);
            }
            userMapper.update(null, update);
        }
        return getProfile(userId);
    }

    private static String normalizePhone(String phone) {
        // 未绑定时统一存 NULL，避免多个账号争用唯一索引中的空字符串。
        return phone == null || phone.isBlank() ? null : phone;
    }
}

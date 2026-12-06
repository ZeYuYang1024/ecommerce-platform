package com.ecommerce.auth.common;

import com.ecommerce.common.result.ErrorCode;

public enum AuthErrorCode implements ErrorCode {
    USER_NOT_FOUND(10001001, "用户不存在"),
    USERNAME_DUPLICATE(10001002, "用户名已存在"),
    PASSWORD_ERROR(10001003, "密码错误"),
    TOKEN_EXPIRED(10001004, "Token 已过期"),
    TOKEN_INVALID(10001005, "Token 无效"),
    USER_FORBIDDEN(10001006, "用户已被禁用"),

    ADMIN_NOT_FOUND(10100001, "管理员不存在"),
    ADMIN_PASSWORD_ERROR(10100002, "管理员密码错误"),
    ADMIN_FORBIDDEN(10100003, "管理员已被禁用"),
    PERMISSION_DENIED(10100004, "没有操作权限"),
    PERMISSION_NOT_FOUND(10100005, "权限不存在"),
    PERMISSION_PARENT_INVALID(10100006, "父级权限不存在或会形成循环"),
    PERMISSION_HAS_CHILDREN(10100007, "权限下仍有子级，无法删除"),
    ROLE_NOT_FOUND(10100008, "角色不存在"),
    MERCHANT_PERMISSIONS_MISSING(10100009, "商家账号暂无后台权限，请联系平台管理员"),
    ;

    private final int code;
    private final String message;

    AuthErrorCode(int code, String message) {
        this.code = code;
        this.message = message;
    }

    @Override
    public int getCode() { return code; }

    @Override
    public String getMessage() { return message; }
}

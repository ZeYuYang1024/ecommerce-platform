package com.ecommerce.merchant.common;

import com.ecommerce.common.result.ErrorCode;

public enum MerchantErrorCode implements ErrorCode {
    MERCHANT_NOT_FOUND(60010001, "商家不存在"),
    MERCHANT_NAME_EXISTS(60010002, "店铺名称已存在"),
    MERCHANT_ALREADY_APPROVED(60010003, "商家已通过审核"),
    MERCHANT_NOT_PENDING(60010004, "商家不在待审核状态"),
    INVALID_AUDIT_ACTION(60010005, "无效的审核操作"),
    MERCHANT_PERMISSION_DENIED(60010006, "没有操作该商家的权限"),
    MERCHANT_NOT_OPERATING(60010007, "当前商家状态不支持关停"),
    REJECTION_REASON_REQUIRED(60010008, "请填写驳回原因");

    private final int code;
    private final String message;

    MerchantErrorCode(int code, String message) {
        this.code = code;
        this.message = message;
    }

    @Override
    public int getCode() {
        return code;
    }

    @Override
    public String getMessage() {
        return message;
    }
}

package com.ecommerce.payment.dto.response;

public record ManualRefundResult(String status, String refundNo, String failureReason) {
}

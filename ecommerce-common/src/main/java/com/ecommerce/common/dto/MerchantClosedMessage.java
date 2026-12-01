package com.ecommerce.common.dto;

public record MerchantClosedMessage(Long merchantId) {
    public static final String TOPIC = "merchant-closed";
}

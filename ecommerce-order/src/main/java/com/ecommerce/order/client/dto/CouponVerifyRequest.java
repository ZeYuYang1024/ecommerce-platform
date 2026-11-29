package com.ecommerce.order.client.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class CouponVerifyRequest {
    private Long userCouponId;
    private Long userId;
    private BigDecimal orderAmount;
}

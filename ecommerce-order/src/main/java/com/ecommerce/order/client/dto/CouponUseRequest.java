package com.ecommerce.order.client.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class CouponUseRequest {
    private Long userCouponId;
    private String orderNo;
}

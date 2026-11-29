package com.ecommerce.common.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class CouponReleaseMessage implements Serializable {
    private static final long serialVersionUID = 1L;

    public static final String TOPIC = "coupon-release";

    private Long userCouponId;
    private String orderNo;
}

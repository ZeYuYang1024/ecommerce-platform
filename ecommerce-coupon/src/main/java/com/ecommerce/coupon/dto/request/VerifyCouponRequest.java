package com.ecommerce.coupon.dto.request;

import lombok.Data;
import java.math.BigDecimal;
import java.util.Map;

@Data
public class VerifyCouponRequest {
    private Long userCouponId;
    private Long userId;
    private BigDecimal orderAmount;
    private Map<Long, BigDecimal> merchantSubtotals;
}

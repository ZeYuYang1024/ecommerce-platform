package com.ecommerce.order.client;

import com.ecommerce.common.dto.CouponVerifyVO;
import com.ecommerce.common.result.Result;
import com.ecommerce.order.client.dto.CouponUseRequest;
import com.ecommerce.order.client.dto.CouponVerifyRequest;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;

@FeignClient(name = "ecommerce-coupon")
public interface CouponClient {

    @PostMapping("/api/v1/internal/coupons/verify")
    Result<CouponVerifyVO> verify(@RequestBody CouponVerifyRequest request);

    @PostMapping("/api/v1/internal/coupons/use")
    Result<Void> use(@RequestBody CouponUseRequest request);

    @PostMapping("/api/v1/internal/coupons/release")
    Result<Void> release(@RequestBody CouponUseRequest request);
}

package com.ecommerce.coupon.controller;

import com.ecommerce.common.dto.CouponVerifyVO;
import com.ecommerce.common.result.Result;
import com.ecommerce.coupon.dto.request.UseCouponRequest;
import com.ecommerce.coupon.dto.request.VerifyCouponRequest;
import com.ecommerce.coupon.service.CouponService;
import com.ecommerce.coupon.checkout.CheckoutAuth;
import com.ecommerce.coupon.checkout.LegacyCoupons;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.ObjectProvider;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/internal")
@RequiredArgsConstructor
public class InternalCouponController {

    private final CouponService couponService;
    private final ObjectProvider<LegacyCoupons> guarded;
    private final CheckoutAuth auth;

    @PostMapping("/coupons/verify")
    public Result<CouponVerifyVO> verify(@RequestBody VerifyCouponRequest request) {
        return Result.ok(couponService.verify(
                request.getUserCouponId(), request.getUserId(), request.getOrderAmount(), request.getMerchantSubtotals()));
    }

    @PostMapping("/coupons/use")
    public Result<Void> use(@RequestBody UseCouponRequest request, HttpServletRequest http) {
        LegacyCoupons legacy = guarded.getIfAvailable();
        if (legacy != null) legacy.use(request.getOrderNo(), request.getUserCouponId(), auth.generation(http));
        else couponService.use(request.getUserCouponId(), request.getOrderNo());
        return Result.ok();
    }

    @PostMapping("/coupons/release")
    public Result<Void> release(@RequestBody UseCouponRequest request, HttpServletRequest http) {
        LegacyCoupons legacy = guarded.getIfAvailable();
        if (legacy != null) legacy.release(request.getOrderNo(), request.getUserCouponId(), auth.generation(http));
        else couponService.release(request.getUserCouponId(), request.getOrderNo());
        return Result.ok();
    }
}

package com.ecommerce.coupon.checkout;

import com.ecommerce.common.checkout.CheckoutV2.*;
import com.ecommerce.common.result.Result;
import com.ecommerce.common.dto.OrderMemberVO;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.*;

import static com.ecommerce.common.checkout.CheckoutV2.*;

@FeignClient(name="ecommerce-order", contextId="couponOrderFacts", url="${checkout.v2.order-url:}")
public interface OrderFacts {
    @GetMapping(SOURCE)
    Result<Source> source(@PathVariable("orderNo") String no, @RequestHeader(TOKEN) String token);

    @GetMapping("/api/v1/internal/orders/no/{orderNo}/member")
    Result<OrderMemberVO> snapshot(@PathVariable("orderNo") String no);

    @GetMapping(OUTCOME)
    Result<Outcome> outcome(@PathVariable("orderNo") String no, @RequestHeader(TOKEN) String token);
}

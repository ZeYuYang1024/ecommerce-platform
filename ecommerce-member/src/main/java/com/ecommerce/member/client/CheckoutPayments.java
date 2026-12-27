package com.ecommerce.member.client;

import com.ecommerce.common.checkout.CheckoutV2.RefundPage;
import com.ecommerce.common.result.Result;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.*;
import static com.ecommerce.common.checkout.CheckoutV2.*;

@FeignClient(name="ecommerce-payment",contextId="memberCheckoutPayments",url="${checkout.v2.payment-url:}")
public interface CheckoutPayments {
    @GetMapping(REFUNDS)
    Result<RefundPage> refunds(@RequestParam(value="orderNo",required=false) String order,
        @RequestParam(value="cursor",required=false) String cursor,@RequestParam("limit") int limit,@RequestHeader(TOKEN) String token);
}

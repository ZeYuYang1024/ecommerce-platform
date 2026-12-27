package com.ecommerce.member.client;

import com.ecommerce.common.checkout.CheckoutV2.*;
import com.ecommerce.common.result.Result;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.*;
import static com.ecommerce.common.checkout.CheckoutV2.*;

@FeignClient(name="ecommerce-order",contextId="memberCheckoutOrders",url="${checkout.v2.order-url:}")
public interface CheckoutOrders {
    @GetMapping(SOURCE)
    Result<Source> source(@PathVariable("orderNo") String order,@RequestHeader(TOKEN) String token);
    @GetMapping(OUTCOME)
    Result<Outcome> outcome(@PathVariable("orderNo") String order,@RequestHeader(TOKEN) String token);
}

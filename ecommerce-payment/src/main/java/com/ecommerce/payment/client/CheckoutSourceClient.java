package com.ecommerce.payment.client;

import com.ecommerce.common.checkout.CheckoutV2;
import com.ecommerce.common.result.Result;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;

@FeignClient(name = "ecommerce-order", contextId = "paymentCheckoutSource")
public interface CheckoutSourceClient {
    @GetMapping(CheckoutV2.SOURCE)
    Result<CheckoutV2.Source> source(@PathVariable("orderNo") String orderNo,
                                     @RequestHeader(CheckoutV2.TOKEN) String token);
}

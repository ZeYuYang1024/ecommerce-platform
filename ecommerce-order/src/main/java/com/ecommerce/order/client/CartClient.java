package com.ecommerce.order.client;

import com.ecommerce.common.result.Result;
import com.ecommerce.common.dto.CheckoutCartLine;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;

import java.util.List;

@FeignClient(name = "ecommerce-cart", fallbackFactory = CartClientFallback.class)
public interface CartClient {

    @PostMapping("/internal/cart/orders/{orderId}")
    Result<Void> removePurchased(@RequestHeader("X-User-Id") Long userId, @PathVariable("orderId") Long orderId,
                                 @RequestBody List<CheckoutCartLine> lines);
}

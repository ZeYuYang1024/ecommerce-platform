package com.ecommerce.cart.controller;

import com.ecommerce.cart.service.CartService;
import com.ecommerce.common.dto.CheckoutCartLine;
import com.ecommerce.common.result.Result;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
public class CheckoutCartController {
    private final CartService cartService;

    public CheckoutCartController(CartService cartService) {
        this.cartService = cartService;
    }

    @PostMapping("/internal/cart/orders/{orderId}")
    public Result<Void> removePurchased(@RequestHeader("X-User-Id") Long userId, @PathVariable Long orderId,
                                        @RequestBody List<CheckoutCartLine> lines) {
        cartService.removePurchased(userId, orderId, lines);
        return Result.ok();
    }
}

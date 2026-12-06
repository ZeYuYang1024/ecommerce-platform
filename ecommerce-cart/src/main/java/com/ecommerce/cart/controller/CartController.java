package com.ecommerce.cart.controller;

import com.ecommerce.cart.dto.CartItem;
import com.ecommerce.cart.dto.MergeCartRequest;
import com.ecommerce.cart.dto.UpdateQuantityRequest;
import com.ecommerce.cart.service.CartRecommendationPublisher;
import com.ecommerce.cart.service.CartService;
import com.ecommerce.common.result.Result;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Getter;
import lombok.Setter;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/v1/cart")
public class CartController {

    private final CartService cartService;
    private final CartRecommendationPublisher recommendationPublisher;

    public CartController(CartService cartService, CartRecommendationPublisher recommendationPublisher) {
        this.cartService = cartService;
        this.recommendationPublisher = recommendationPublisher;
    }

    @GetMapping
    public Result<List<CartItem>> getCart(@RequestHeader("X-User-Id") Long userId) {
        return Result.ok(cartService.getCart(userId));
    }

    @GetMapping("/count")
    public Result<Integer> getCount(@RequestHeader("X-User-Id") Long userId) {
        return Result.ok(cartService.getCount(userId));
    }

    @PostMapping("/items")
    public Result<Void> addItem(@RequestHeader("X-User-Id") Long userId,
                                 @RequestBody AddItemRequest item) {
        if (cartService.addItem(userId, item, item.getClientRequestId())) {
            recommendationPublisher.added(userId, item);
        }
        return Result.ok();
    }

    @GetMapping("/add-requests/{clientRequestId}")
    public ResponseEntity<Result<Boolean>> getAddReceipt(@RequestHeader("X-User-Id") Long userId,
                                                         @PathVariable String clientRequestId,
                                                         @RequestParam Long skuId,
                                                         @RequestParam int quantity) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(Result.ok(cartService.hasAddReceipt(userId, clientRequestId, skuId, quantity)));
    }

    @Getter
    @Setter
    public static class AddItemRequest extends CartItem {
        @JsonProperty(access = JsonProperty.Access.WRITE_ONLY)
        private String clientRequestId;
    }

    @PutMapping("/items/{skuId}")
    public Result<Void> updateQuantity(@RequestHeader("X-User-Id") Long userId,
                                        @PathVariable Long skuId,
                                        @RequestBody UpdateQuantityRequest request) {
        cartService.updateQuantity(userId, skuId, request.getQuantity());
        return Result.ok();
    }

    @PostMapping("/items/{skuId}/quantity-adjustment")
    public Result<Void> adjustQuantity(@RequestHeader("X-User-Id") Long userId, @PathVariable Long skuId,
                                       @RequestBody QuantityAdjustment request) {
        cartService.adjustQuantity(userId, skuId, request.delta());
        return Result.ok();
    }

    public record QuantityAdjustment(int delta) {}

    @DeleteMapping("/items/{skuId}")
    public Result<Void> removeItem(@RequestHeader("X-User-Id") Long userId,
                                    @PathVariable Long skuId) {
        cartService.removeItem(userId, skuId);
        return Result.ok();
    }

    @DeleteMapping
    public Result<Void> clearCart(@RequestHeader("X-User-Id") Long userId) {
        cartService.clearCart(userId);
        return Result.ok();
    }

    @PutMapping("/items/{skuId}/check")
    public Result<Void> toggleCheck(@RequestHeader("X-User-Id") Long userId,
                                     @PathVariable Long skuId, @RequestBody(required = false) CheckRequest request) {
        if (request == null || request.checked() == null) cartService.toggleCheck(userId, skuId);
        else cartService.setChecked(userId, skuId, request.checked());
        return Result.ok();
    }

    public record CheckRequest(Boolean checked) {}

    @PostMapping("/merge")
    public Result<Void> mergeCart(@RequestHeader("X-User-Id") Long userId,
                                   @RequestBody MergeCartRequest request) {
        cartService.mergeCart(userId, request.getAnonymousToken());
        return Result.ok();
    }
}

package com.ecommerce.order.client;

import com.ecommerce.common.result.Result;
import org.springframework.cloud.openfeign.FallbackFactory;
import org.springframework.stereotype.Component;

@Component
public class CartClientFallback implements FallbackFactory<CartClient> {
    @Override
    public CartClient create(Throwable cause) {
        return (userId, orderId, lines) -> unavailable();
    }

    public static Result<Void> unavailable() {
        return Result.fail(503, "购物车更新暂不可用，请重试");
    }
}

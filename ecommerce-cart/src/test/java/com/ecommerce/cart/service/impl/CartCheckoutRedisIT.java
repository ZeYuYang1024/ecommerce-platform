package com.ecommerce.cart.service.impl;

import com.ecommerce.cart.config.RedisConfig;
import com.ecommerce.cart.controller.CheckoutCartController;
import com.ecommerce.common.exception.GlobalExceptionHandler;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// Run with -Dtest=CartCheckoutRedisIT against local Redis using SPRING_DATA_REDIS_PASSWORD.
class CartCheckoutRedisIT {
    @Test
    void cleanupRemovesOnlyPurchasedLinesOncePerOrder() throws Exception {
        var config = new RedisStandaloneConfiguration("127.0.0.1", 6379);
        config.setPassword(System.getenv("SPRING_DATA_REDIS_PASSWORD"));
        var factory = new LettuceConnectionFactory(config);
        factory.afterPropertiesSet();
        try {
            var redis = new RedisConfig().redisTemplate(factory);
            redis.afterPropertiesSet();
            var service = new CartServiceImpl(redis, ids -> {
                throw new AssertionError("Checkout cleanup should not call the catalog");
            });
            var mvc = MockMvcBuilders.standaloneSetup(new CheckoutCartController(service))
                    .setControllerAdvice(new GlobalExceptionHandler())
                    .build();
            // Negative IDs keep the fixture outside the application user ID range.
            long userId = ThreadLocalRandom.current().nextLong(Long.MIN_VALUE, 0);
            String key = "cart:user:" + userId;
            String receipt = key + ":checkout:9";
            var items = redis.<String, String>opsForHash();
            String purchased = "{\"skuId\":1,\"quantity\":1,\"checked\":true,\"lineId\":\"first\"}";
            String unchecked = "{\"skuId\":2,\"quantity\":1,\"checked\":false,\"lineId\":\"second\"}";
            try {
                items.putAll(key, Map.of("1", purchased, "2", unchecked));
                cleanup(mvc, userId);

                assertThat(items.entries(key)).containsExactlyEntriesOf(Map.of("2", unchecked));
                assertThat(redis.opsForValue().get(receipt)).isEqualTo("true");

                // A matching line makes the receipt the only protection against a second removal.
                items.put(key, "1", purchased);
                cleanup(mvc, userId);
                assertThat(items.get(key, "1")).isEqualTo(purchased);
            } finally {
                redis.delete(List.of(key, receipt));
            }
        } finally {
            factory.destroy();
        }
    }

    private static void cleanup(MockMvc mvc, long userId) throws Exception {
        mvc.perform(post("/internal/cart/orders/9")
                        .header("X-User-Id", userId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                [{"skuId":"1","quantity":1,"lineId":"first","addedCount":"0"}]
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));
    }
}

package com.ecommerce.cart.service.impl;

import com.ecommerce.cart.config.RedisConfig;
import com.ecommerce.common.dto.CheckoutCartLine;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

import static org.assertj.core.api.Assertions.assertThat;

// Run with -Dtest=CartCheckoutRedisIT against local Redis using SPRING_DATA_REDIS_PASSWORD.
class CartCheckoutRedisIT {
    @Test
    void cleanupRemovesOnlyPurchasedLinesOncePerOrder() {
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
            // Negative IDs keep the fixture outside the application user ID range.
            long userId = ThreadLocalRandom.current().nextLong(Long.MIN_VALUE, 0);
            String key = "cart:user:" + userId;
            String receipt = key + ":checkout:9";
            var items = redis.<String, String>opsForHash();
            String purchased = "{\"skuId\":1,\"quantity\":1,\"checked\":true,\"lineId\":\"first\"}";
            String unchecked = "{\"skuId\":2,\"quantity\":1,\"checked\":false,\"lineId\":\"second\"}";
            var lines = List.of(new CheckoutCartLine(1L, 1, "first", 0L));
            try {
                items.putAll(key, Map.of("1", purchased, "2", unchecked));
                service.removePurchased(userId, 9L, lines);

                assertThat(items.entries(key)).containsExactlyEntriesOf(Map.of("2", unchecked));
                assertThat(redis.opsForValue().get(receipt)).isEqualTo("true");

                // A matching line makes the receipt the only protection against a second removal.
                items.put(key, "1", purchased);
                service.removePurchased(userId, 9L, lines);
                assertThat(items.get(key, "1")).isEqualTo(purchased);
            } finally {
                redis.delete(List.of(key, receipt));
            }
        } finally {
            factory.destroy();
        }
    }
}

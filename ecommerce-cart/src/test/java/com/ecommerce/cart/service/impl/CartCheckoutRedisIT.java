package com.ecommerce.cart.service.impl;

import com.ecommerce.cart.client.ProductClient;
import com.ecommerce.cart.config.RedisConfig;
import com.ecommerce.cart.controller.CheckoutCartController;
import com.ecommerce.common.exception.GlobalExceptionHandler;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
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
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void cleanupRemovesOnlyPurchasedLinesOncePerOrder(boolean purchasedLinePresent) throws Exception {
        var config = new RedisStandaloneConfiguration("127.0.0.1", 6379);
        config.setPassword(System.getenv("SPRING_DATA_REDIS_PASSWORD"));
        try (var context = new AnnotationConfigApplicationContext()) {
            context.registerBean(LettuceConnectionFactory.class, () -> new LettuceConnectionFactory(config));
            context.registerBean(ProductClient.class, () -> ids -> {
                throw new AssertionError("Checkout cleanup should not call the catalog");
            });
            context.register(RedisConfig.class, CartServiceImpl.class, CheckoutCartController.class);
            context.refresh();
            var mvc = MockMvcBuilders.standaloneSetup(context.getBean(CheckoutCartController.class))
                    .setControllerAdvice(new GlobalExceptionHandler())
                    .build();
            // Check the stored bytes independently of the service's configured serializers.
            var redis = new StringRedisTemplate(context.getBean(LettuceConnectionFactory.class));
            // Negative IDs keep the fixture outside the application user ID range.
            long userId = ThreadLocalRandom.current().nextLong(Long.MIN_VALUE, 0);
            String key = "cart:user:" + userId;
            String receipt = key + ":checkout:9";
            var items = redis.<String, String>opsForHash();
            String purchased = "{\"skuId\":1,\"quantity\":1,\"checked\":true,\"lineId\":\"first\"}";
            String unchecked = "{\"skuId\":2,\"quantity\":1,\"checked\":false,\"lineId\":\"second\"}";
            try {
                items.put(key, "2", unchecked);
                // If the line is already gone the transaction only writes the receipt.
                if (purchasedLinePresent) items.put(key, "1", purchased);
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

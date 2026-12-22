package com.ecommerce.cart.service.impl;

import com.ecommerce.cart.common.CartErrorCode;
import com.ecommerce.cart.client.ProductClient;
import com.ecommerce.cart.config.RedisConfig;
import com.ecommerce.cart.dto.CartItem;
import com.ecommerce.common.dto.CheckoutCartLine;
import com.ecommerce.common.dto.SkuBatchVO;
import com.ecommerce.common.result.BusinessException;
import com.ecommerce.common.result.Result;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.SessionCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class CartServiceImplTest {

    private StringRedisTemplate redisTemplate;
    private HashOperations<String, Object, Object> hashOps;
    private CartServiceImpl service;
    private ProductClient products;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        redisTemplate = mock(StringRedisTemplate.class);
        hashOps = mock(HashOperations.class);
        when(redisTemplate.opsForHash()).thenReturn(hashOps);
        doAnswer(invocation -> ((SessionCallback) invocation.getArgument(0)).execute(redisTemplate))
                .when(redisTemplate).execute(any(SessionCallback.class));
        when(redisTemplate.exec()).thenReturn(List.of(true));
        products = mock(ProductClient.class);
        service = new CartServiceImpl(redisTemplate, products);
    }

    private CartItem createItem(Long skuId, BigDecimal price, int qty) {
        CartItem item = new CartItem();
        item.setSkuId(skuId); item.setSpuId(100L); item.setName("Test");
        item.setPrice(price); item.setQuantity(qty); item.setChecked(true);
        return item;
    }

    private SkuBatchVO catalogItem(BigDecimal price, int status) {
        SkuBatchVO snapshot = new SkuBatchVO();
        snapshot.setSkuId(1L);
        snapshot.setSpuId(100L);
        snapshot.setSkuName("Test");
        snapshot.setPrice(price);
        snapshot.setSpuStatus(status);
        return snapshot;
    }

    @Nested
    class AddTests {
        @Test
        void shouldAddNewItem() throws Exception {
            when(products.getSkus(List.of(1L))).thenReturn(Result.ok(List.of(catalogItem(new BigDecimal("99.00"), 1))));
            CartItem item = createItem(1L, new BigDecimal("99.00"), 1);
            when(hashOps.get(anyString(), eq("1"))).thenReturn(null);
            service.addItem(1L, item);
            verify(hashOps).put(eq("cart:user:1"), eq("1"), anyString());
            verify(redisTemplate).expire(anyString(), eq(30L), eq(TimeUnit.DAYS));
            verify(redisTemplate, never()).opsForValue();
        }

        @Test
        void usesTheProductNameWhenTheCartAndCatalogSkuNamesAreBlank() {
            SkuBatchVO snapshot = catalogItem(BigDecimal.ONE, 1);
            snapshot.setSkuName(" ");
            snapshot.setSpuName("衬衫");
            when(products.getSkus(List.of(1L))).thenReturn(Result.ok(List.of(snapshot)));
            CartItem item = createItem(1L, BigDecimal.ONE, 1);
            item.setName(null);

            service.addItem(1L, item);

            verify(hashOps).put(eq("cart:user:1"), eq("1"), contains("\"name\":\"衬衫\""));
        }

        @Test
        void shouldIncrementQuantityWhenExisting() throws Exception {
            when(products.getSkus(List.of(1L))).thenReturn(Result.ok(List.of(catalogItem(new BigDecimal("99.00"), 1))));
            when(hashOps.get("cart:user:1", "1"))
                    .thenReturn("{\"skuId\":1,\"spuId\":100,\"name\":\"Test\",\"price\":99.00,\"quantity\":2,\"checked\":true}");
            service.addItem(1L, createItem(1L, new BigDecimal("99.00"), 1));
            verify(hashOps).put(eq("cart:user:1"), eq("1"), contains("\"quantity\":3"));
        }

        @Test
        void shouldRejectQuantityOverflowWithoutUpdatingCart() {
            when(products.getSkus(List.of(1L))).thenReturn(Result.ok(List.of(catalogItem(new BigDecimal("99.00"), 1))));
            when(hashOps.get("cart:user:1", "1")).thenReturn(
                    "{\"skuId\":1,\"spuId\":100,\"name\":\"Test\",\"price\":99.00,\"quantity\":2147483647,\"checked\":true}");

            assertThatThrownBy(() -> service.addItem(1L, createItem(1L, new BigDecimal("99.00"), 1)))
                    .isInstanceOf(BusinessException.class);

            verify(hashOps, never()).put(anyString(), anyString(), anyString());
        }

        @Test
        void shouldRejectZeroQuantity() {
            CartItem item = createItem(1L, new BigDecimal("99.00"), 0);
            assertThatThrownBy(() -> service.addItem(1L, item))
                    .isInstanceOf(BusinessException.class);
        }

        @Test
        void catalogFailureIsDistinctFromAnUnavailableSku() {
            CartItem item = createItem(1L, BigDecimal.ONE, 1);
            when(products.getSkus(List.of(1L)))
                    .thenReturn(Result.fail(503, "暂时无法读取商品信息"), Result.ok(List.of()));

            assertThatThrownBy(() -> service.addItem(1L, item))
                    .isInstanceOfSatisfying(BusinessException.class,
                            failure -> assertThat(failure.getErrorCode()).isEqualTo(CartErrorCode.CATALOG_UNAVAILABLE));
            assertThatThrownBy(() -> service.addItem(1L, item))
                    .isInstanceOfSatisfying(BusinessException.class,
                            failure -> assertThat(failure.getErrorCode()).isEqualTo(CartErrorCode.PRODUCT_UNAVAILABLE));
            verifyNoInteractions(hashOps);
        }

        @Test
        void shouldRejectNegativeQuantity() {
            CartItem item = createItem(1L, new BigDecimal("99.00"), -1);
            assertThatThrownBy(() -> service.addItem(1L, item))
                    .isInstanceOf(BusinessException.class);
        }

        @Test
        void shouldSetCheckedTrueWhenNull() throws Exception {
            when(products.getSkus(List.of(1L))).thenReturn(Result.ok(List.of(catalogItem(new BigDecimal("99.00"), 1))));
            CartItem item = createItem(1L, new BigDecimal("99.00"), 1);
            item.setChecked(null);
            when(hashOps.get(anyString(), anyString())).thenReturn(null);
            service.addItem(1L, item);
            assertThat(item.getChecked()).isTrue();
        }
    }

    @Nested
    class AddRequestTests {
        private static final String CART_KEY = "cart:user:1";
        private static final String RECEIPT_KEY = "cart:user:1:add:add-1";
        private ValueOperations<String, String> values;

        @BeforeEach
        @SuppressWarnings("unchecked")
        void setUpReceipts() {
            values = mock(ValueOperations.class);
            when(redisTemplate.opsForValue()).thenReturn(values);
        }

        @Test
        void writesTheCartAndReceiptTogetherAndReplaysAfterItemDeletion() {
            when(products.getSkus(List.of(1L))).thenReturn(Result.ok(List.of(catalogItem(BigDecimal.ONE, 1))));
            when(values.get(RECEIPT_KEY)).thenReturn(null, null, "1:2");

            assertThat(service.addItem(1L, createItem(1L, BigDecimal.ONE, 2), "add-1")).isTrue();
            service.removeItem(1L, 1L);
            assertThat(service.addItem(1L, createItem(1L, BigDecimal.ONE, 2), "add-1")).isFalse();

            InOrder transaction = inOrder(redisTemplate, hashOps, values);
            transaction.verify(redisTemplate).watch(List.of(CART_KEY, RECEIPT_KEY));
            transaction.verify(values).get(RECEIPT_KEY);
            transaction.verify(redisTemplate).multi();
            transaction.verify(hashOps).put(eq(CART_KEY), eq("1"), contains("\"quantity\":2"));
            transaction.verify(values).set(RECEIPT_KEY, "1:2", 24L, TimeUnit.HOURS);
            transaction.verify(redisTemplate).exec();
            transaction.verify(hashOps).delete(CART_KEY, "1");
            transaction.verify(values).get(RECEIPT_KEY);
            verify(hashOps).put(eq(CART_KEY), eq("1"), anyString());
            verify(redisTemplate).exec();
            verify(products).getSkus(List.of(1L));
        }

        @Test
        void rechecksTheReceiptWhenAConcurrentAdditionWins() {
            when(values.get(RECEIPT_KEY)).thenReturn(null, null, "1:2");
            when(products.getSkus(List.of(1L))).thenReturn(Result.ok(List.of(catalogItem(BigDecimal.ONE, 1))));
            when(redisTemplate.exec()).thenReturn(List.of());

            assertThat(service.addItem(1L, createItem(1L, BigDecimal.ONE, 2), "add-1")).isFalse();

            verify(redisTemplate, times(2)).watch(List.of(CART_KEY, RECEIPT_KEY));
            verify(redisTemplate).exec();
            verify(redisTemplate).unwatch();
            verify(hashOps).put(eq(CART_KEY), eq("1"), anyString());
        }

        @Test
        void rejectsReusingTheReceiptWithADifferentSkuOrQuantity() {
            when(values.get(RECEIPT_KEY)).thenReturn("1:2");

            for (CartItem item : List.of(createItem(2L, BigDecimal.ONE, 2), createItem(1L, BigDecimal.ONE, 1))) {
                assertThatThrownBy(() -> service.addItem(1L, item, "add-1"))
                        .isInstanceOfSatisfying(ResponseStatusException.class,
                                failure -> assertThat(failure.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
            }

            verifyNoInteractions(products, hashOps);
            verify(redisTemplate, never()).multi();
        }

        @Test
        void rejectsAConflictingReceiptWrittenBeforeTheTransaction() {
            when(values.get(RECEIPT_KEY)).thenReturn(null, "2:2");
            when(products.getSkus(List.of(1L))).thenReturn(Result.ok(List.of(catalogItem(BigDecimal.ONE, 1))));

            assertThatThrownBy(() -> service.addItem(1L, createItem(1L, BigDecimal.ONE, 2), "add-1"))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            failure -> assertThat(failure.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));

            verify(redisTemplate).unwatch();
            verify(redisTemplate, never()).multi();
            verifyNoInteractions(hashOps);
        }

        @Test
        void scopesReceiptsToTheBuyer() {
            when(values.get(RECEIPT_KEY)).thenReturn("1:2");
            when(products.getSkus(List.of(1L))).thenReturn(Result.ok(List.of(catalogItem(BigDecimal.ONE, 1))));

            assertThat(service.addItem(2L, createItem(1L, BigDecimal.ONE, 1), "add-1")).isTrue();
            assertThat(service.addItem(1L, createItem(1L, BigDecimal.ONE, 2), "add-1")).isFalse();

            verify(values).set("cart:user:2:add:add-1", "1:1", 24L, TimeUnit.HOURS);
            verify(hashOps).get("cart:user:2", "1");
            verify(hashOps).put(eq("cart:user:2"), eq("1"), contains("\"quantity\":1"));
            verifyNoMoreInteractions(hashOps);
        }

        @Test
        void discardsTheCartChangeWhenTheReceiptCannotBeQueued() {
            when(products.getSkus(List.of(1L))).thenReturn(Result.ok(List.of(catalogItem(BigDecimal.ONE, 1))));
            doThrow(new IllegalStateException("receipt write failed")).doNothing()
                    .when(values).set(RECEIPT_KEY, "1:2", 24L, TimeUnit.HOURS);

            assertThatThrownBy(() -> service.addItem(1L, createItem(1L, BigDecimal.ONE, 2), "add-1"))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessage("receipt write failed");
            verify(redisTemplate).discard();
            verify(redisTemplate, never()).exec();

            assertThat(service.addItem(1L, createItem(1L, BigDecimal.ONE, 2), "add-1")).isTrue();
            verify(redisTemplate).exec();
        }

        @Test
        void rejectsMalformedRequestIdsBeforeReadingTheCart() {
            assertThatThrownBy(() -> service.addItem(1L, createItem(1L, BigDecimal.ONE, 2), " "))
                    .isInstanceOf(IllegalArgumentException.class);
            verifyNoInteractions(values, products, hashOps);
        }

        @Test
        void checksOnlyTheBuyersReceiptAndFindsAnAdditionThatCommitsLater() {
            when(values.get(RECEIPT_KEY)).thenReturn(null, "1:2");

            assertThat(service.hasAddReceipt(1L, "add-1", 1L, 2)).isFalse();
            assertThat(service.hasAddReceipt(1L, "add-1", 1L, 2)).isTrue();
            assertThat(service.hasAddReceipt(2L, "add-1", 1L, 2)).isFalse();

            verify(values, times(2)).get(RECEIPT_KEY);
            verify(values).get("cart:user:2:add:add-1");
            verifyNoMoreInteractions(values);
            verifyNoInteractions(products, hashOps);
            verify(redisTemplate, never()).execute(any(SessionCallback.class));
        }

        @Test
        void rejectsReceiptLookupsWithADifferentSkuOrQuantity() {
            when(values.get(RECEIPT_KEY)).thenReturn("1:2");

            assertThatThrownBy(() -> service.hasAddReceipt(1L, "add-1", 2L, 2))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            failure -> assertThat(failure.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
            assertThatThrownBy(() -> service.hasAddReceipt(1L, "add-1", 1L, 1))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            failure -> assertThat(failure.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
        }

        @Test
        void rejectsInvalidReceiptQueriesBeforeReadingRedis() {
            assertThatThrownBy(() -> service.hasAddReceipt(1L, " ", 1L, 2))
                    .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> service.hasAddReceipt(1L, "add-1", 0L, 2))
                    .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> service.hasAddReceipt(1L, "add-1", 1L, 0))
                    .isInstanceOf(IllegalArgumentException.class);

            verify(redisTemplate, never()).opsForValue();
            verifyNoInteractions(values, products, hashOps);
        }
    }

    @Nested
    class UpdateQuantityTests {
        @Test
        void adjustsCurrentQuantityAgainWhenTransactionRetries() {
            when(hashOps.get("cart:user:1", "1")).thenReturn(
                    "{\"skuId\":1,\"quantity\":1,\"addedCount\":0}",
                    "{\"skuId\":1,\"quantity\":2,\"addedCount\":1}");
            when(redisTemplate.exec()).thenReturn(List.of(), List.of(true));

            service.adjustQuantity(1L, 1L, 1);

            verify(hashOps).put(eq("cart:user:1"), eq("1"), contains("\"quantity\":3"));
        }

        @Test
        void shouldUpdateQuantity() throws Exception {
            when(hashOps.get("cart:user:1", "1"))
                    .thenReturn("{\"skuId\":1,\"spuId\":100,\"name\":\"Test\",\"price\":99.00,\"quantity\":1,\"checked\":true}");
            service.updateQuantity(1L, 1L, 5);
            verify(hashOps).put(eq("cart:user:1"), eq("1"), anyString());
        }

        @Test
        void shouldDeleteWhenQuantityZero() {
            when(hashOps.get("cart:user:1", "1"))
                    .thenReturn("{\"skuId\":1,\"spuId\":100,\"name\":\"Test\",\"price\":99.00,\"quantity\":1,\"checked\":true}");
            service.updateQuantity(1L, 1L, 0);
            verify(hashOps).delete("cart:user:1", "1");
            verify(redisTemplate).watch("cart:user:1");
        }

        @Test
        void shouldRejectNegativeQuantity() {
            assertThatThrownBy(() -> service.updateQuantity(1L, 1L, -1))
                    .isInstanceOf(BusinessException.class);
        }

        @Test
        void shouldThrowWhenItemNotFound() {
            when(hashOps.get(anyString(), eq("999"))).thenReturn(null);
            assertThatThrownBy(() -> service.updateQuantity(1L, 999L, 1))
                    .isInstanceOf(BusinessException.class)
                    .extracting(e -> ((BusinessException) e).getErrorCode().getCode())
                    .isEqualTo(CartErrorCode.CART_ITEM_NOT_FOUND.getCode());
        }
    }

    @Nested
    class RemoveTests {
        @Test
        void checkoutCleanupSerializesReceiptEvenWhenLineIsAlreadyGone() {
            RedisConnectionFactory factory = mock(RedisConnectionFactory.class);
            RedisConnection connection = mock(RedisConnection.class, RETURNS_SELF);
            when(factory.getConnection()).thenReturn(connection);
            when(connection.exec()).thenReturn(List.of(true));
            var template = new RedisConfig().redisTemplate(factory);

            new CartServiceImpl(template, products).removePurchased(1L, 9L,
                    List.of(new CheckoutCartLine(1L, 1, "line", 0L)));

            verify(connection).set("cart:user:1:checkout:9".getBytes(UTF_8), "true".getBytes(UTF_8));
            verify(connection).exec();
        }

        @Test
        void shouldRemoveItem() {
            service.removeItem(1L, 1L);
            verify(hashOps).delete("cart:user:1", "1");
        }

        @Test
        @SuppressWarnings("unchecked")
        void checkoutCleanupPreservesLaterAdditionsAndRunsOnlyOnce() {
            ValueOperations<String, String> values = mock(ValueOperations.class);
            when(redisTemplate.opsForValue()).thenReturn(values);
            String receipt = "cart:user:1:checkout:9";
            when(redisTemplate.hasKey(receipt)).thenReturn(false, true);
            when(hashOps.get("cart:user:1", "1")).thenReturn(
                    "{\"skuId\":1,\"quantity\":2,\"lineId\":\"first-line\",\"addedCount\":1}");
            when(hashOps.get("cart:user:1", "2")).thenReturn(
                    "{\"skuId\":2,\"quantity\":3,\"lineId\":\"replacement-line\",\"addedCount\":0}");

            var lines = List.of(new CheckoutCartLine(1L, 2, "first-line", 0L),
                    new CheckoutCartLine(2L, 3, "old-line", 0L));
            service.removePurchased(1L, 9L, lines);
            service.removePurchased(1L, 9L, lines);

            verify(hashOps).put(eq("cart:user:1"), eq("1"), contains("\"quantity\":1"));
            verify(hashOps, never()).put(eq("cart:user:1"), eq("2"), anyString());
            verify(hashOps, never()).delete(anyString(), any());
            verify(values).set(receipt, "true");
            verify(redisTemplate).exec();
            verify(redisTemplate).unwatch();
        }

        @Test
        @SuppressWarnings("unchecked")
        void checkoutCleanupSkipsMissingQuantitiesAndCleansValidLines() {
            ValueOperations<String, String> values = mock(ValueOperations.class);
            when(redisTemplate.opsForValue()).thenReturn(values);
            when(hashOps.get("cart:user:1", "1")).thenReturn("{\"skuId\":1,\"lineId\":\"bad\"}");
            when(hashOps.get("cart:user:1", "2")).thenReturn("{\"skuId\":2,\"quantity\":1,\"lineId\":\"valid\"}");

            service.removePurchased(1L, 9L, List.of(new CheckoutCartLine(1L, 1, "bad", 0L),
                    new CheckoutCartLine(2L, 1, "valid", 0L)));

            verify(hashOps, never()).delete("cart:user:1", "1");
            verify(hashOps).delete("cart:user:1", "2");
            verify(values).set("cart:user:1:checkout:9", "true");
            verify(redisTemplate).exec();
        }

        @Test
        void checkoutCleanupReleasesWatchWhenCartReadFails() {
            when(hashOps.get("cart:user:1", "1")).thenThrow(new IllegalStateException("cart read failed"));

            assertThatThrownBy(() -> service.removePurchased(1L, 9L, List.of(new CheckoutCartLine(1L, 1, "line", 0L))))
                    .isInstanceOf(IllegalStateException.class).hasMessage("cart read failed");

            verify(redisTemplate).unwatch();
            verify(redisTemplate, never()).multi();
            verify(redisTemplate, never()).discard();
        }

        @Test
        @SuppressWarnings("unchecked")
        void checkoutCleanupRecalculatesRemainingQuantityAfterWatchConflict() {
            ValueOperations<String, String> values = mock(ValueOperations.class);
            when(redisTemplate.opsForValue()).thenReturn(values);
            when(hashOps.get("cart:user:1", "1")).thenReturn(
                    "{\"skuId\":1,\"quantity\":1,\"lineId\":\"line\",\"addedCount\":0}",
                    "{\"skuId\":1,\"quantity\":2,\"lineId\":\"line\",\"addedCount\":1}");
            when(redisTemplate.exec()).thenReturn(List.of(), List.of(true, true));

            service.removePurchased(1L, 9L, List.of(new CheckoutCartLine(1L, 1, "line", 0L)));

            verify(hashOps).delete("cart:user:1", "1");
            verify(hashOps).put(eq("cart:user:1"), eq("1"), contains("\"quantity\":1"));
            verify(values, times(2)).set("cart:user:1:checkout:9", "true");
            verify(redisTemplate, times(2)).exec();
        }

        @Test
        @SuppressWarnings("unchecked")
        void checkoutCleanupDiscardsQueuedChangesWhenReceiptCannotBeWritten() {
            ValueOperations<String, String> values = mock(ValueOperations.class);
            when(redisTemplate.opsForValue()).thenReturn(values);
            when(hashOps.get("cart:user:1", "1")).thenReturn(
                    "{\"skuId\":1,\"quantity\":1,\"lineId\":\"first-line\",\"addedCount\":0}");
            doThrow(new IllegalStateException("receipt write failed")).doNothing()
                    .when(values).set("cart:user:1:checkout:9", "true");
            var lines = List.of(new CheckoutCartLine(1L, 1, "first-line", 0L));

            assertThatThrownBy(() -> service.removePurchased(1L, 9L, lines))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessage("receipt write failed");
            verify(redisTemplate).discard();
            verify(redisTemplate, never()).exec();

            service.removePurchased(1L, 9L, lines);

            verify(redisTemplate).exec();
        }
    }

    @Nested
    class ClearTests {
        @Test
        void shouldClearCart() {
            service.clearCart(1L);
            verify(redisTemplate).delete("cart:user:1");
        }
    }

    @Nested
    class ToggleCheckTests {
        @Test
        void shouldToggleFromTrueToFalse() throws Exception {
            when(hashOps.get("cart:user:1", "1"))
                    .thenReturn("{\"skuId\":1,\"spuId\":100,\"name\":\"Test\",\"price\":99.00,\"quantity\":1,\"checked\":true}");
            service.toggleCheck(1L, 1L);
            verify(hashOps).put(eq("cart:user:1"), eq("1"), anyString());
        }

        @Test
        void shouldToggleFromFalseToTrue() throws Exception {
            when(hashOps.get("cart:user:1", "1"))
                    .thenReturn("{\"skuId\":1,\"spuId\":100,\"name\":\"Test\",\"price\":99.00,\"quantity\":1,\"checked\":false}");
            service.toggleCheck(1L, 1L);
            verify(hashOps).put(eq("cart:user:1"), eq("1"), anyString());
            verify(redisTemplate).watch("cart:user:1");
        }

        @Test
        void shouldThrowWhenItemNotFound() {
            when(hashOps.get(anyString(), eq("999"))).thenReturn(null);
            assertThatThrownBy(() -> service.toggleCheck(1L, 999L))
                    .isInstanceOf(BusinessException.class);
        }
    }

    @Nested
    class GetCartTests {
        @Test
        void downlistedItemStaysVisibleButCannotBeAddedOrPurchased() {
            when(hashOps.entries("cart:user:1")).thenReturn(Map.of("1",
                    "{\"skuId\":1,\"spuId\":100,\"name\":\"Test\",\"price\":99.00,\"quantity\":1,\"checked\":true}"));
            when(products.getSkus(List.of(1L))).thenReturn(Result.ok(List.of(catalogItem(new BigDecimal("99.00"), 0))));

            assertThat(service.getCart(1L)).singleElement().satisfies(item -> {
                assertThat(item.getAvailable()).isFalse();
                assertThat(item.getChecked()).isTrue();
            });
            assertThatThrownBy(() -> service.addItem(1L, createItem(1L, BigDecimal.ONE, 1)))
                    .isInstanceOf(BusinessException.class);
            verify(hashOps, never()).put(anyString(), anyString(), anyString());
        }

        @Test
        void shouldReturnCartItems() {
            Map<Object, Object> entries = new HashMap<>();
            entries.put("1", "{\"skuId\":1,\"spuId\":100,\"name\":\"Test\",\"price\":99.00,\"quantity\":1,\"checked\":true}");
            when(hashOps.entries("cart:user:1")).thenReturn(entries);

            var items = service.getCart(1L);
            assertThat(items).hasSize(1);
            assertThat(items.get(0).getSkuId()).isEqualTo(1L);
        }

        @Test
        void shouldReturnEmptyListWhenCartEmpty() {
            when(hashOps.entries("cart:user:1")).thenReturn(new HashMap<>());
            assertThat(service.getCart(1L)).isEmpty();
        }

        @Test
        void shouldHydrateLegacySkuOnlyItemWithoutChangingQuantityOrSelection() {
            when(hashOps.entries("cart:user:1")).thenReturn(Map.of("1",
                    "{\"skuId\":1,\"quantity\":2,\"checked\":false}"));
            SkuBatchVO snapshot = new SkuBatchVO();
            snapshot.setSkuId(1L);
            snapshot.setSpuId(100L);
            snapshot.setSkuName("Black / 42");
            snapshot.setPrice(new BigDecimal("99.00"));
            when(products.getSkus(List.of(1L))).thenReturn(Result.ok(List.of(snapshot)));

            CartItem item = service.getCart(1L).getFirst();
            assertThat(item.getSpuId()).isEqualTo(100L);
            assertThat(item.getName()).isEqualTo("Black / 42");
            assertThat(item.getPrice()).isEqualByComparingTo("99.00");
            assertThat(item.getQuantity()).isEqualTo(2);
            assertThat(item.getChecked()).isFalse();
        }
    }

    @Nested
    class GetCountTests {
        @Test
        void shouldReturnTotalQuantity() {
            Map<Object, Object> entries = new HashMap<>();
            entries.put("1", "{\"skuId\":1,\"spuId\":100,\"name\":\"A\",\"price\":10.00,\"quantity\":2,\"checked\":true}");
            entries.put("2", "{\"skuId\":2,\"spuId\":100,\"name\":\"B\",\"price\":20.00,\"quantity\":3,\"checked\":true}");
            when(hashOps.entries("cart:user:1")).thenReturn(entries);

            assertThat(service.getCount(1L)).isEqualTo(5);
        }

        @Test
        void shouldReturnZeroWhenCartEmpty() {
            when(hashOps.entries("cart:user:1")).thenReturn(new HashMap<>());
            assertThat(service.getCount(1L)).isEqualTo(0);
        }

        @Test
        void shouldRejectTotalQuantityOverflow() {
            when(hashOps.entries("cart:user:1")).thenReturn(Map.of(
                    "1", "{\"skuId\":1,\"quantity\":2147483647}",
                    "2", "{\"skuId\":2,\"quantity\":1}"));

            assertThatThrownBy(() -> service.getCount(1L))
                    .isInstanceOf(BusinessException.class);
        }
    }

    @Nested
    class MergeTests {
        @Test
        void shouldNotPartiallyMergeOrDeleteAnonymousCartWhenQuantityOverflows() {
            when(hashOps.entries("cart:user:anon:token")).thenReturn(Map.of(
                    "1", "{\"skuId\":1,\"quantity\":1}",
                    "2", "{\"skuId\":2,\"quantity\":1}"));
            when(hashOps.get("cart:user:1", "1")).thenReturn("{\"skuId\":1,\"quantity\":1}");
            when(hashOps.get("cart:user:1", "2")).thenReturn(
                    "{\"skuId\":2,\"quantity\":2147483647}");
            when(hashOps.entries("cart:user:1")).thenReturn(Map.of(
                    "2", "{\"skuId\":2,\"quantity\":2147483647}"));

            assertThatThrownBy(() -> service.mergeCart(1L, "token"))
                    .isInstanceOf(BusinessException.class);

            verify(hashOps, never()).put(anyString(), anyString(), anyString());
            verify(redisTemplate, never()).delete("cart:user:anon:token");
        }
    }

    @Nested
    class BoundaryTests {
        @Test
        void shouldHandleLargeQuantity() throws Exception {
            when(products.getSkus(List.of(1L))).thenReturn(Result.ok(List.of(catalogItem(new BigDecimal("0.01"), 1))));
            CartItem item = createItem(1L, new BigDecimal("0.01"), Integer.MAX_VALUE);
            when(hashOps.get(anyString(), anyString())).thenReturn(null);
            assertThatCode(() -> service.addItem(1L, item)).doesNotThrowAnyException();
        }

        @Test
        void shouldHandleZeroPrice() throws Exception {
            when(products.getSkus(List.of(1L))).thenReturn(Result.ok(List.of(catalogItem(BigDecimal.ZERO, 1))));
            CartItem item = createItem(1L, BigDecimal.ZERO, 1);
            when(hashOps.get(anyString(), anyString())).thenReturn(null);
            assertThatCode(() -> service.addItem(1L, item)).doesNotThrowAnyException();
        }

        @Test
        void shouldHandleVeryLargePrice() throws Exception {
            when(products.getSkus(List.of(1L))).thenReturn(Result.ok(List.of(catalogItem(new BigDecimal("99999999.99"), 1))));
            CartItem item = createItem(1L, new BigDecimal("99999999.99"), 1);
            when(hashOps.get(anyString(), anyString())).thenReturn(null);
            assertThatCode(() -> service.addItem(1L, item)).doesNotThrowAnyException();
        }
    }
}

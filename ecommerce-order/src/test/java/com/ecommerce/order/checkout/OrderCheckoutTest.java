package com.ecommerce.order.checkout;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.ecommerce.common.constant.OrderStatus;
import com.ecommerce.common.dto.CheckoutCartLine;
import com.ecommerce.common.result.BusinessException;
import com.ecommerce.common.result.Result;
import com.ecommerce.order.client.CartClient;
import com.ecommerce.order.client.LogisticsClient;
import com.ecommerce.order.common.OrderErrorCode;
import com.ecommerce.order.entity.Order;
import com.ecommerce.order.entity.OrderItem;
import com.ecommerce.order.lifecycle.policy.OrderPaymentWindow;
import com.ecommerce.order.mapper.OrderItemMapper;
import com.ecommerce.order.mapper.OrderMapper;
import com.ecommerce.order.query.OrderQueriesFixture;
import com.ecommerce.order.query.view.OrderViews;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Duration;
import java.util.List;

class OrderCheckoutTest {
    private static final long BUYER = 77L;
    private static final long ORDER_ID = 41L;
    private static final String ORDER_NUMBER = "ORDER-CART-41";

    private final OrderMapper orders = mock(OrderMapper.class);
    private final OrderItemMapper items = mock(OrderItemMapper.class);
    private final CartClient cart = mock(CartClient.class);
    private final LogisticsClient logistics = mock(LogisticsClient.class);
    private OrderCheckout checkout;

    @BeforeEach
    void setUp() {
        org.mockito.Mockito.lenient()
                .doCallRealMethod()
                .when(items)
                .findByOrderIds(org.mockito.ArgumentMatchers.anyList());
        var views = new OrderViews(new OrderPaymentWindow(Duration.ofMinutes(30)));
        var details = OrderQueriesFixture.create(orders, items, logistics, null, views);
        checkout =
                OrderCheckoutFixture.create(
                        orders, items, null, cart, null, null, null, null, details, views);
    }

    @Test
    void cartCleanupCapsMultiLinePurchaseAndPreservesFirstCartLineIdentity() {
        order(OrderStatus.PAID);
        when(items.selectList(any()))
                .thenReturn(List.of(item(100L, 1), item(100L, 2), item(101L, 4)));
        var requested =
                List.of(
                        new CheckoutCartLine(100L, 5, "original-cart-line", 8L),
                        new CheckoutCartLine(100L, 4, "replacement-cart-line", 13L),
                        new CheckoutCartLine(101L, 2, "another-sku", 5L),
                        new CheckoutCartLine(102L, 1, "not-purchased", 2L));
        var effective =
                List.of(
                        new CheckoutCartLine(100L, 3, "original-cart-line", 8L),
                        new CheckoutCartLine(101L, 2, "another-sku", 5L));
        Result<Void> downstream = Result.fail(409, "cart fixture conflict");
        when(cart.removePurchased(BUYER, ORDER_ID, effective)).thenReturn(downstream);

        assertThat(cleanup(BUYER, requested)).isSameAs(downstream);
        verify(cart).removePurchased(BUYER, ORDER_ID, effective);
    }

    @ParameterizedTest
    @ValueSource(ints = {OrderStatus.CANCELLED, OrderStatus.REFUNDED})
    void terminalOrdersSkipCartWrites(int status) {
        order(status);
        assertThat(cleanup(BUYER, List.of(new CheckoutCartLine(100L, 1, "line", 2L))).getCode())
                .isEqualTo(200);
        verifyNoInteractions(cart);
    }

    @Test
    void wrongBuyerCannotReachCartOrLogistics() {
        when(orders.selectOne(any())).thenReturn(null);
        assertThatThrownBy(
                        () ->
                                cleanup(
                                        BUYER + 1,
                                        List.of(new CheckoutCartLine(100L, 1, "line", 1L))))
                .isInstanceOfSatisfying(
                        BusinessException.class,
                        error ->
                                assertThat(error.getErrorCode())
                                        .isEqualTo(OrderErrorCode.ORDER_NOT_FOUND));
        verifyNoInteractions(cart, logistics);
    }

    private void order(int status) {
        var order = new Order();
        order.setId(ORDER_ID);
        order.setUserId(BUYER);
        order.setOrderNo(ORDER_NUMBER);
        order.setStatus(status);
        when(orders.selectOne(any())).thenReturn(order);
        when(orders.selectById(ORDER_ID)).thenReturn(order);
    }

    private OrderItem item(long sku, int quantity) {
        var item = new OrderItem();
        item.setOrderId(ORDER_ID);
        item.setSkuId(sku);
        item.setQuantity(quantity);
        return item;
    }

    private Result<Void> cleanup(Long buyer, List<CheckoutCartLine> lines) {
        return checkout.cleanPurchasedCart(buyer, ORDER_NUMBER, lines);
    }
}

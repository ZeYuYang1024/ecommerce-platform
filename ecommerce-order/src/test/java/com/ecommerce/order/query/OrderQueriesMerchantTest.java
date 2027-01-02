package com.ecommerce.order.query;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ecommerce.common.result.Result;
import com.ecommerce.order.client.LogisticsClient;
import com.ecommerce.order.client.ProductSpuClient;
import com.ecommerce.order.entity.Order;
import com.ecommerce.order.entity.OrderItem;
import com.ecommerce.order.lifecycle.policy.OrderPaymentWindow;
import com.ecommerce.order.mapper.OrderItemMapper;
import com.ecommerce.order.mapper.OrderMapper;
import com.ecommerce.order.query.scope.OrderMerchantScope;
import com.ecommerce.order.query.view.OrderViews;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.Collections;
import java.util.List;

@ExtendWith(MockitoExtension.class)
class OrderQueriesMerchantTest {

    @Mock private OrderMapper orderMapper;
    @Mock private OrderItemMapper itemMapper;
    @Mock private ProductSpuClient productSpuClient;
    @Mock private LogisticsClient logisticsClient;
    private OrderQueries.Management queries;

    @BeforeEach
    void setUp() {
        lenient().doCallRealMethod().when(itemMapper).findByOrderIds(anyList());
        var scope = new OrderMerchantScope(itemMapper, productSpuClient);
        queries =
                new OrderQueriesImpl(
                        orderMapper,
                        itemMapper,
                        logisticsClient,
                        scope,
                        new OrderViews(new OrderPaymentWindow(Duration.ofMinutes(30))));
    }

    @Nested
    class ListByMerchantTests {
        @Test
        void shouldReturnEmptyWhenNoSpuIds() {
            when(productSpuClient.getSpuIdsByMerchant(100L))
                    .thenReturn(Result.ok(Collections.emptyList()));
            var result = queries.merchantOrders(100L, 1, 10, null);
            assertThat(result.getTotal()).isEqualTo(0);
            assertThat(result.getRecords()).isEmpty();
        }

        @Test
        void shouldReturnEmptyWhenFeignFails() {
            when(productSpuClient.getSpuIdsByMerchant(anyLong()))
                    .thenThrow(new RuntimeException("timeout"));
            var result = queries.merchantOrders(100L, 1, 10, null);
            assertThat(result.getTotal()).isEqualTo(0);
        }

        @Test
        void shouldReturnEmptyWhenNoOrderItems() {
            when(productSpuClient.getSpuIdsByMerchant(100L)).thenReturn(Result.ok(List.of(1L, 2L)));
            when(itemMapper.selectList(any(LambdaQueryWrapper.class)))
                    .thenReturn(Collections.emptyList());
            var result = queries.merchantOrders(100L, 1, 10, null);
            assertThat(result.getTotal()).isEqualTo(0);
        }

        @Test
        void shouldReturnOrdersWhenMatchFound() {
            when(productSpuClient.getSpuIdsByMerchant(100L)).thenReturn(Result.ok(List.of(1L)));

            OrderItem item = new OrderItem();
            item.setOrderId(10L);
            item.setSpuId(1L);
            when(itemMapper.selectList(any(LambdaQueryWrapper.class)))
                    .thenReturn(Collections.singletonList(item), Collections.singletonList(item));

            Order order = new Order();
            order.setId(10L);
            order.setOrderNo("ORD001");
            order.setUserId(1L);
            order.setTotalAmount(new BigDecimal("99.00"));
            order.setStatus(1);
            order.setReceiverName("测试");
            order.setReceiverPhone("138");
            order.setReceiverAddress("地址");

            Page<Order> orderPage = new Page<>(1, 10, 1);
            orderPage.setRecords(Collections.singletonList(order));
            when(orderMapper.selectPage(any(Page.class), any(LambdaQueryWrapper.class)))
                    .thenReturn(orderPage);

            var result = queries.merchantOrders(100L, 1, 10, null);
            OrderQueriesFixture.assertStableOrder(orderMapper);
            assertThat(result.getTotal()).isEqualTo(1);
            assertThat(result.getRecords().get(0).getOrderNo()).isEqualTo("ORD001");
        }

        @Test
        void shouldFilterByStatus() {
            when(productSpuClient.getSpuIdsByMerchant(100L)).thenReturn(Result.ok(List.of(1L)));

            OrderItem item = new OrderItem();
            item.setOrderId(10L);
            item.setSpuId(1L);
            when(itemMapper.selectList(any(LambdaQueryWrapper.class)))
                    .thenReturn(Collections.singletonList(item));

            Page<Order> orderPage = new Page<>(1, 10, 0);
            orderPage.setRecords(Collections.emptyList());
            when(orderMapper.selectPage(any(Page.class), any(LambdaQueryWrapper.class)))
                    .thenReturn(orderPage);

            var result = queries.merchantOrders(100L, 1, 10, 3);
            assertThat(result.getTotal()).isEqualTo(0);
        }

        @Test
        void shouldHandleDuplicateSpuIdsInOrders() {
            when(productSpuClient.getSpuIdsByMerchant(100L)).thenReturn(Result.ok(List.of(1L, 2L)));

            // Two items from same order (different SPUs)
            OrderItem item1 = new OrderItem();
            item1.setOrderId(10L);
            item1.setSpuId(1L);
            OrderItem item2 = new OrderItem();
            item2.setOrderId(10L);
            item2.setSpuId(2L);
            when(itemMapper.selectList(any(LambdaQueryWrapper.class)))
                    .thenReturn(List.of(item1, item2), List.of(item1, item2));

            Order order = new Order();
            order.setId(10L);
            order.setOrderNo("ORD001");
            order.setUserId(1L);
            order.setTotalAmount(new BigDecimal("99.00"));
            order.setStatus(1);

            Page<Order> orderPage = new Page<>(1, 10, 1);
            orderPage.setRecords(Collections.singletonList(order));
            when(orderMapper.selectPage(any(Page.class), any(LambdaQueryWrapper.class)))
                    .thenReturn(orderPage);

            var result = queries.merchantOrders(100L, 1, 10, null);
            assertThat(result.getTotal()).isEqualTo(1); // deduplicated
        }
    }

    @Nested
    class BoundaryTests {
        @Test
        void shouldHandleNullSpuIdsResponse() {
            when(productSpuClient.getSpuIdsByMerchant(anyLong())).thenReturn(Result.ok(null));
            var result = queries.merchantOrders(100L, 1, 10, null);
            assertThat(result.getRecords()).isEmpty();
        }

        @Test
        void shouldHandleMaxPage() {
            when(productSpuClient.getSpuIdsByMerchant(100L))
                    .thenReturn(Result.ok(Collections.emptyList()));
            var result = queries.merchantOrders(100L, Integer.MAX_VALUE, 100, null);
            assertThat(result.getRecords()).isEmpty();
        }

        @Test
        void shouldHandleMinPage() {
            when(productSpuClient.getSpuIdsByMerchant(100L))
                    .thenReturn(Result.ok(Collections.emptyList()));
            var result = queries.merchantOrders(100L, 1, 1, null);
            assertThat(result.getRecords()).isEmpty();
        }

        @Test
        void shouldHandleNullStatus() {
            when(productSpuClient.getSpuIdsByMerchant(100L))
                    .thenReturn(Result.ok(Collections.emptyList()));
            var result = queries.merchantOrders(100L, 1, 10, null);
            assertThat(result).isNotNull();
        }
    }
}

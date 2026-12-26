package com.ecommerce.order.internalapi;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ecommerce.common.result.Result;
import com.ecommerce.order.client.ProductSpuClient;
import com.ecommerce.order.entity.Order;
import com.ecommerce.order.entity.OrderItem;
import com.ecommerce.order.lifecycle.policy.OrderPaymentWindow;
import com.ecommerce.order.mapper.OrderItemMapper;
import com.ecommerce.order.mapper.OrderMapper;
import com.ecommerce.order.query.scope.OrderMerchantScope;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;

@ExtendWith(MockitoExtension.class)
class OrderInternalApiBehaviorTest {
    @Mock private OrderMapper orderMapper;
    @Mock private OrderItemMapper itemMapper;
    @Mock private ProductSpuClient productSpuClient;

    private OrderInternalApi api;

    @BeforeEach
    void setUp() {
        lenient()
                .doCallRealMethod()
                .when(orderMapper)
                .findForReconciliation(
                        nullable(LocalDateTime.class), nullable(LocalDateTime.class));
        var window = new OrderPaymentWindow(Duration.ofMinutes(30));
        api =
                new OrderInternalApiImpl(
                        orderMapper,
                        itemMapper,
                        productSpuClient,
                        new OrderMerchantScope(itemMapper, productSpuClient),
                        window);
    }

    @Test
    void shouldListForRecon() {
        var order = new Order();
        order.setOrderNo("ORD-RECON");
        order.setStatus(1);
        order.setTotalAmount(new BigDecimal("17.00"));
        order.setUpdatedAt(LocalDateTime.of(2026, 5, 28, 13, 0));
        when(orderMapper.selectList(any(LambdaQueryWrapper.class)))
                .thenReturn(Collections.singletonList(order));

        var orders = api.reconciliationByCreatedAt(null, null);

        assertThat(orders).hasSize(1);
        var row = orders.getFirst();
        assertThat(row.getOrderNo()).isEqualTo("ORD-RECON");
        assertThat(row.getAmount()).isEqualByComparingTo("17.00");
        assertThat(row.getStatus()).isEqualTo(1);
        assertThat(row.getUpdatedAt()).isEqualTo(order.getUpdatedAt());
    }

    @Test
    void shouldListOrderNosByMerchant() {
        doCallRealMethod().when(itemMapper).findByOrderIds(anyList());
        when(productSpuClient.getSpuIdsByMerchant(100L)).thenReturn(Result.ok(List.of(1L, 2L)));

        OrderItem item1 = new OrderItem();
        item1.setOrderId(10L);
        item1.setSpuId(1L);
        OrderItem item2 = new OrderItem();
        item2.setOrderId(11L);
        item2.setSpuId(2L);
        when(itemMapper.selectList(any(LambdaQueryWrapper.class)))
                .thenReturn(List.of(item1, item2));

        Order order1 = new Order();
        order1.setId(10L);
        order1.setOrderNo("ORD001");
        Order order2 = new Order();
        order2.setId(11L);
        order2.setOrderNo("ORD002");
        when(orderMapper.selectList(any(LambdaQueryWrapper.class)))
                .thenReturn(List.of(order1, order2));

        List<String> orderNos = api.merchantOrderNumbers(100L);

        assertThat(orderNos).containsExactlyInAnyOrder("ORD001", "ORD002");
    }
}

package com.ecommerce.order.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ecommerce.common.result.BusinessException;
import com.ecommerce.common.result.Result;
import com.ecommerce.order.client.LogisticsClient;
import com.ecommerce.order.client.ProductSpuClient;
import com.ecommerce.order.client.dto.FulfillmentSummaryVO;
import com.ecommerce.order.common.OrderErrorCode;
import com.ecommerce.order.dto.response.OrderSummaryVO;
import com.ecommerce.order.dto.response.OrderVO;
import com.ecommerce.order.entity.Order;
import com.ecommerce.order.entity.OrderItem;
import com.ecommerce.order.lifecycle.policy.OrderPaymentWindow;
import com.ecommerce.order.mapper.OrderItemMapper;
import com.ecommerce.order.mapper.OrderMapper;
import com.ecommerce.order.query.scope.OrderMerchantScope;
import com.ecommerce.order.query.view.OrderViews;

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
class OrderQueriesBehaviorTest {
    @Mock private OrderMapper orderMapper;
    @Mock private OrderItemMapper itemMapper;
    @Mock private ProductSpuClient productSpuClient;
    @Mock private LogisticsClient logisticsClient;

    private OrderQueries queries;
    private OrderQueries.Management management;
    private Order order;

    @BeforeEach
    void setUp() {
        lenient().doCallRealMethod().when(itemMapper).findByOrderIds(anyList());
        var views = new OrderViews(new OrderPaymentWindow(Duration.ofMinutes(30)));
        var scope = new OrderMerchantScope(itemMapper, productSpuClient);
        var implementation =
                new OrderQueriesImpl(orderMapper, itemMapper, logisticsClient, scope, views);
        queries = implementation;
        management = implementation;
        order = new Order();
        order.setId(1L);
        order.setOrderNo("202605091200000001");
        order.setUserId(1L);
        order.setTotalAmount(new BigDecimal("6999.00"));
        order.setStatus(0);
        order.setReceiverName("receiver");
        order.setReceiverPhone("13800001111");
        order.setReceiverAddress("address");
    }

    @Test
    void shouldGetOrderWithItems() {
        when(orderMapper.selectById(1L)).thenReturn(order);
        OrderItem historicalItem = new OrderItem();
        historicalItem.setOrderId(1L);
        historicalItem.setName(" 旧订单名称 ");
        when(itemMapper.selectList(any(LambdaQueryWrapper.class)))
                .thenReturn(List.of(historicalItem));
        when(logisticsClient.getFulfillmentSummary(List.of(1L)))
                .thenReturn(Result.ok(List.of(buildFulfillmentSummary(1L, "WAITING_SHIP", "待发货"))));

        OrderVO vo = queries.buyerDetail(1L, 1L);

        assertThat(vo.getOrderNo()).isEqualTo("202605091200000001");
        assertThat(vo.getStatusText()).isNotBlank();
        assertThat(vo.getFulfillmentStatus()).isEqualTo("WAITING_SHIP");
        assertThat(vo.getFulfillmentStatusText()).isEqualTo("待发货");
        assertThat(vo.getItems())
                .extracting(OrderVO.OrderItemVO::getName)
                .containsExactly(" 旧订单名称 ");
        verify(productSpuClient, never()).batchQuerySkus(anyList());
    }

    @Test
    void shouldRejectOrderAccessForDifferentUser() {
        order.setUserId(9L);
        when(orderMapper.selectById(1L)).thenReturn(order);

        assertThatThrownBy(() -> queries.buyerDetail(1L, 1L))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(OrderErrorCode.ORDER_FORBIDDEN);
    }

    @Test
    void shouldThrowWhenOrderNotFound() {
        when(orderMapper.selectById(999L)).thenReturn(null);

        assertThatThrownBy(() -> queries.buyerDetail(1L, 999L))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    void shouldListUserOrdersWithPagination() {
        Page<Order> mockPage = new Page<>(1, 10, 1);
        mockPage.setRecords(Collections.singletonList(order));
        when(orderMapper.selectPage(any(Page.class), any(LambdaQueryWrapper.class)))
                .thenReturn(mockPage);
        when(logisticsClient.getFulfillmentSummary(List.of(1L)))
                .thenReturn(Result.ok(List.of(buildFulfillmentSummary(1L, "DISPATCHED", "已发货"))));

        Page<OrderVO> result = queries.buyerOrders(1L, 1, 10, null);
        OrderQueriesFixture.assertStableOrder(orderMapper);

        assertThat(result.getRecords()).hasSize(1);
        assertThat(result.getTotal()).isEqualTo(1);
        assertThat(result.getRecords().getFirst().getFulfillmentStatus()).isEqualTo("DISPATCHED");
    }

    @Test
    void shouldListUserOrderSummariesWithCompactItemPreview() {
        order.setCreatedAt(LocalDateTime.of(2026, 5, 20, 10, 15));
        Page<Order> mockPage = new Page<>(1, 2, 1);
        mockPage.setRecords(Collections.singletonList(order));
        OrderItem firstItem = new OrderItem();
        firstItem.setOrderId(1L);
        firstItem.setName("Phone");
        firstItem.setQuantity(1);
        OrderItem secondItem = new OrderItem();
        secondItem.setOrderId(1L);
        secondItem.setName("Case");
        secondItem.setQuantity(2);
        when(orderMapper.selectPage(any(Page.class), any(LambdaQueryWrapper.class)))
                .thenReturn(mockPage);
        when(itemMapper.selectList(any(LambdaQueryWrapper.class)))
                .thenReturn(List.of(firstItem, secondItem));

        List<OrderSummaryVO> result = queries.buyerSummaries(1L, 2);
        OrderQueriesFixture.assertStableOrder(orderMapper);

        assertThat(result).hasSize(1);
        assertThat(result.getFirst().getOrderNo()).isEqualTo("202605091200000001");
        assertThat(result.getFirst().getStatusText()).isNotBlank();
        assertThat(result.getFirst().getFirstItemName()).isEqualTo("Phone");
        assertThat(result.getFirst().getItemCount()).isEqualTo(3);
    }

    @Test
    void shouldSkipItemLookupWhenListingEmptyUserOrderSummaries() {
        Page<Order> mockPage = new Page<>(1, 5, 0);
        mockPage.setRecords(Collections.emptyList());
        when(orderMapper.selectPage(any(Page.class), any(LambdaQueryWrapper.class)))
                .thenReturn(mockPage);

        List<OrderSummaryVO> result = queries.buyerSummaries(1L, 5);

        assertThat(result).isEmpty();
        verify(itemMapper, never()).selectList(any(LambdaQueryWrapper.class));
    }

    @Test
    void shouldListAllAdminOrdersWithPagination() {
        Page<Order> mockPage = new Page<>(1, 10, 1);
        mockPage.setRecords(Collections.singletonList(order));
        when(orderMapper.selectPage(any(Page.class), any(LambdaQueryWrapper.class)))
                .thenReturn(mockPage);

        Page<OrderVO> result = management.platformOrders(1, 10, 0);
        OrderQueriesFixture.assertStableOrder(orderMapper);

        assertThat(result.getRecords()).hasSize(1);
    }

    @Test
    void shouldShowRefundedStatusText() {
        order.setStatus(5);
        when(orderMapper.selectById(1L)).thenReturn(order);
        when(itemMapper.selectList(any(LambdaQueryWrapper.class)))
                .thenReturn(Collections.emptyList());

        assertThat(queries.buyerDetail(1L, 1L).getStatusText()).isEqualTo("REFUNDED");
    }

    private FulfillmentSummaryVO buildFulfillmentSummary(
            Long orderId, String status, String statusText) {
        FulfillmentSummaryVO summary = new FulfillmentSummaryVO();
        summary.setOrderId(orderId);
        summary.setFulfillmentStatus(status);
        summary.setFulfillmentStatusText(statusText);
        return summary;
    }
}

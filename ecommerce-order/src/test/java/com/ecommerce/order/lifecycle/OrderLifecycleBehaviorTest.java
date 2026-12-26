package com.ecommerce.order.lifecycle;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ecommerce.common.dto.CompensationRefundRequest;
import com.ecommerce.common.dto.OrderInventoryMessage;
import com.ecommerce.common.dto.OrderPaidMessage;
import com.ecommerce.common.dto.SeckillStockReleaseMessage;
import com.ecommerce.common.outbox.OutboxService;
import com.ecommerce.common.result.BusinessException;
import com.ecommerce.common.result.Result;
import com.ecommerce.order.client.MemberClient;
import com.ecommerce.order.client.ProductSpuClient;
import com.ecommerce.order.common.OrderErrorCode;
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
class OrderLifecycleBehaviorTest {
    @Mock private OrderMapper orderMapper;
    @Mock private OrderItemMapper itemMapper;
    @Mock private ProductSpuClient productSpuClient;
    @Mock private OutboxService outboxService;
    @Mock private MemberClient memberClient;

    private OrderLifecycle lifecycle;
    private OrderLifecycle.Events events;
    private Order order;

    @BeforeEach
    void setUp() {
        var window = new OrderPaymentWindow(Duration.ofMinutes(30));
        var scope = new OrderMerchantScope(itemMapper, productSpuClient);
        var writes = new OrderLifecycleImpl(orderMapper, itemMapper, window, scope, outboxService);
        lifecycle = writes;
        events = new OrderPaymentEvents(orderMapper, writes);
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
    void shouldCancelPendingOrderAndEnqueueReleaseMessage() {
        order.setPointsReservationNo("PR-CANCEL-1");
        order.setSeckillItemId(71L);
        when(orderMapper.selectById(1L)).thenReturn(order);
        when(orderMapper.transitionStatus(1L, 0, 4)).thenReturn(true);
        when(itemMapper.selectList(any(LambdaQueryWrapper.class)))
                .thenReturn(Collections.emptyList());

        lifecycle.cancelByBuyer(1L, 1L);

        verify(orderMapper).transitionStatus(1L, 0, 4);
        verify(outboxService)
                .enqueue(
                        eq("order"),
                        eq("202605091200000001"),
                        eq("order-cancelled"),
                        any(OrderInventoryMessage.class));
        verify(outboxService)
                .enqueue(
                        eq("order"),
                        eq("202605091200000001"),
                        eq("seckill-stock-release"),
                        any(SeckillStockReleaseMessage.class));
        verify(memberClient, never()).releasePoints(anyString(), any());
    }

    @Test
    void shouldRejectCancelNonPending() {
        order.setStatus(1);
        when(orderMapper.selectById(1L)).thenReturn(order);

        assertThatThrownBy(() -> lifecycle.cancelByBuyer(1L, 1L))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(OrderErrorCode.ORDER_NOT_PENDING);
    }

    @Test
    void shouldNotReleaseInventoryOrPointsIfPaymentWinsTheStatusUpdate() {
        order.setPointsReservationNo("PR-RACE");
        when(orderMapper.selectById(1L)).thenReturn(order);
        when(orderMapper.transitionStatus(1L, 0, 4)).thenReturn(false);

        assertThatThrownBy(() -> lifecycle.cancelByBuyer(1L, 1L))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(OrderErrorCode.ORDER_NOT_PENDING);
        verify(outboxService, never()).enqueue(anyString(), anyString(), anyString(), any());
        verify(memberClient, never()).releasePoints(anyString(), any());
    }

    @Test
    void shouldRejectCancelForDifferentUser() {
        order.setUserId(9L);
        when(orderMapper.selectById(1L)).thenReturn(order);

        assertThatThrownBy(() -> lifecycle.cancelByBuyer(1L, 1L))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(OrderErrorCode.ORDER_FORBIDDEN);
    }

    @Test
    void shouldCancelPendingOrderWhenInventoryCompensationMessageArrives() {
        order.setStatus(0);
        when(orderMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(order);
        when(orderMapper.transitionStatus(1L, 0, 4)).thenReturn(true);

        events.onPaymentStatus(new OrderPaidMessage("202605091200000001", 4, LocalDateTime.now()));

        verify(orderMapper).transitionStatus(1L, 0, 4);
    }

    @Test
    void shouldRequestRefundWhenInventoryFailsAfterPaymentConfirmation() {
        order.setStatus(1);
        when(orderMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(order);
        when(orderMapper.transitionStatus(1L, 1, 4)).thenReturn(true);

        events.onPaymentStatus(new OrderPaidMessage("202605091200000001", 4, LocalDateTime.now()));

        verify(orderMapper).transitionStatus(1L, 1, 4);
        verify(outboxService)
                .enqueue(
                        eq("order"),
                        eq(order.getOrderNo()),
                        eq(CompensationRefundRequest.TOPIC),
                        any(CompensationRefundRequest.class));
    }

    @Test
    void latePaymentOnCancelledOrderRequestsCompensationRefund() {
        order.setStatus(4);
        when(orderMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(order);

        events.onPaymentStatus(new OrderPaidMessage(order.getOrderNo(), 1, LocalDateTime.now()));
        verify(orderMapper, never()).transitionStatus(any(), anyInt(), anyInt());

        verify(outboxService)
                .enqueue(
                        eq("order"),
                        eq(order.getOrderNo()),
                        eq(CompensationRefundRequest.TOPIC),
                        any(CompensationRefundRequest.class));
    }

    @Test
    void shouldRejectManualRefundedStatusTransition() {
        order.setStatus(1);
        when(orderMapper.selectById(1L)).thenReturn(order);

        assertThatThrownBy(() -> lifecycle.updateFromAdmin(1L, 5, "super_admin", null))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(OrderErrorCode.ORDER_FORBIDDEN);
    }

    @Test
    void shouldRejectManualUpdateFromPaidToShipped() {
        order.setStatus(1);
        when(orderMapper.selectById(1L)).thenReturn(order);

        assertThatThrownBy(() -> lifecycle.updateFromAdmin(1L, 2, "super_admin", null))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(OrderErrorCode.ORDER_FORBIDDEN);

        verify(orderMapper, never()).transitionStatus(any(), anyInt(), anyInt());
    }

    @Test
    void shouldRejectManualUpdateFromShippedToCompleted() {
        order.setStatus(2);
        when(orderMapper.selectById(1L)).thenReturn(order);

        assertThatThrownBy(() -> lifecycle.updateFromAdmin(1L, 3, "super_admin", null))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(OrderErrorCode.ORDER_FORBIDDEN);

        verify(orderMapper, never()).transitionStatus(any(), anyInt(), anyInt());
    }

    @Test
    void shouldRejectInvalidStatusTransitionFromPendingToCompleted() {
        order.setStatus(0);
        when(orderMapper.selectById(1L)).thenReturn(order);

        assertThatThrownBy(() -> lifecycle.updateFromAdmin(1L, 3, "super_admin", null))
                .isInstanceOf(BusinessException.class);

        verify(orderMapper, never()).transitionStatus(any(), anyInt(), anyInt());
    }

    @Test
    void shouldRejectMerchantStatusUpdateForOrderOutsideMerchantScope() {
        when(orderMapper.selectById(1L)).thenReturn(order);
        when(productSpuClient.getSpuIdsByMerchant(100L)).thenReturn(Result.ok(List.of(10L)));
        OrderItem foreignItem = new OrderItem();
        foreignItem.setOrderId(1L);
        foreignItem.setSpuId(99L);
        when(itemMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(foreignItem));

        assertThatThrownBy(() -> lifecycle.updateFromAdmin(1L, 3, "merchant", 100L))
                .isInstanceOf(BusinessException.class);

        verify(orderMapper, never()).transitionStatus(any(), anyInt(), anyInt());
    }
}

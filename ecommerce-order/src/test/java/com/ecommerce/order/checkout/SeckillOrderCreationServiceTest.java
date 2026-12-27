package com.ecommerce.order.checkout;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ecommerce.common.dto.OrderInventoryMessage;
import com.ecommerce.common.dto.OrderItemMessage;
import com.ecommerce.common.dto.SeckillOrderMessage;
import com.ecommerce.common.outbox.OutboxService;
import com.ecommerce.order.entity.Order;
import com.ecommerce.order.entity.OrderItem;
import com.ecommerce.order.mapper.OrderItemMapper;
import com.ecommerce.order.mapper.OrderMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SeckillOrderCreationServiceTest {
    @Mock private OrderMapper orders;
    @Mock private OrderItemMapper items;
    @Mock private OutboxService outbox;
    @InjectMocks private SeckillOrderCreationService service;

    @Test
    void createsPendingOrderAndRequestsNormalInventoryReservation() {
        when(orders.selectOne(any(LambdaQueryWrapper.class))).thenReturn(null);
        SeckillOrderMessage message = message();

        service.accept(message);

        ArgumentCaptor<Order> orderCaptor = ArgumentCaptor.forClass(Order.class);
        ArgumentCaptor<OrderItem> itemCaptor = ArgumentCaptor.forClass(OrderItem.class);
        verify(orders).insert(orderCaptor.capture());
        verify(items).insert(itemCaptor.capture());
        assertThat(orderCaptor.getValue().getOrderNo()).isEqualTo("SK-1");
        assertThat(orderCaptor.getValue().getTotalAmount()).isEqualByComparingTo("9.99");
        assertThat(orderCaptor.getValue().getReceiverAddress()).isEqualTo("1 Main St");
        assertThat(orderCaptor.getValue().getSeckillItemId()).isEqualTo(71L);
        assertThat(itemCaptor.getValue().getSkuId()).isEqualTo(91L);
        assertThat(itemCaptor.getValue().getPrice()).isEqualByComparingTo("9.99");
        var inventory = ArgumentCaptor.forClass(OrderInventoryMessage.class);
        verify(outbox).enqueue(org.mockito.ArgumentMatchers.eq("order"), org.mockito.ArgumentMatchers.eq("SK-1"),
                org.mockito.ArgumentMatchers.eq("order-created"), inventory.capture());
        assertThat(inventory.getValue().getOrderNo()).isEqualTo("SK-1");
        assertThat(inventory.getValue().getTransactionId()).isNotBlank();
        assertThat(inventory.getValue().getIdempotencyKey()).isEqualTo("order-created:SK-1");
        assertThat(inventory.getValue().getItems()).containsExactly(new OrderItemMessage(91L, 1));
    }

    @Test
    void ignoresRedeliveryAfterMatchingOrderWasCreated() {
        Order existing = new Order();
        existing.setOrderNo("SK-1");
        existing.setUserId(101L);
        existing.setCheckoutFingerprint("fingerprint-1");
        when(orders.selectOne(any(LambdaQueryWrapper.class))).thenReturn(existing);

        service.accept(message());

        verify(orders, never()).insert(any(Order.class));
        verify(items, never()).insert(any(OrderItem.class));
        verify(outbox, never()).enqueue(any(), any(), any(), any());
    }

    private SeckillOrderMessage message() {
        return new SeckillOrderMessage("SK-1", "sk-client-1", "fingerprint-1", 71L, 101L,
                91L, 11L, 2001L, "Limited item", new BigDecimal("9.99"), "Ada", "12345678", "1 Main St");
    }
}

package com.ecommerce.inventory.consumer;

import com.ecommerce.common.dto.OrderInventoryMessage;
import com.ecommerce.common.dto.OrderItemMessage;
import com.ecommerce.inventory.service.InventoryMessageService;
import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;

@ExtendWith(MockitoExtension.class)
class InventoryConsumptionListenerTest {
    @Mock
    private InventoryMessageService inventory;

    @Test
    void shouldSubscribeToStockConsumed() {
        var subscription = InventoryConsumptionListener.class.getAnnotation(RocketMQMessageListener.class);
        assertThat(subscription).isNotNull();
        assertThat(subscription.topic()).isEqualTo("order-stock-consumed");
    }

    @Test
    void shouldDelegateOriginalConsumptionMessageOnce() {
        var message = consumptionMessage();

        new InventoryConsumptionListener(inventory).onMessage(message);

        verify(inventory).handleConsumption(same(message));
        verifyNoMoreInteractions(inventory);
        assertThat(message).isEqualTo(new OrderInventoryMessage("ORD-91", null, null, List.of(
                new OrderItemMessage(4294967311L, 2), new OrderItemMessage(22L, 3))));
    }

    @Test
    void shouldPropagateConsumptionFailureUnchanged() {
        var message = consumptionMessage();
        var failure = new IllegalStateException("consumption failed");
        doThrow(failure).when(inventory).handleConsumption(same(message));
        var listener = new InventoryConsumptionListener(inventory);

        assertThatThrownBy(() -> listener.onMessage(message)).isSameAs(failure);

        verify(inventory).handleConsumption(same(message));
        verifyNoMoreInteractions(inventory);
    }

    private OrderInventoryMessage consumptionMessage() {
        return JsonMapper.builder().build().readValue("""
                {"orderNo":"ORD-91","items":[{"skuId":4294967311,"quantity":2},{"skuId":22,"quantity":3}]}
                """, OrderInventoryMessage.class);
    }
}

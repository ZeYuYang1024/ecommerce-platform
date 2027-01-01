package com.ecommerce.inventory.consumer;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ecommerce.common.dto.ProductCreatedMessage;
import com.ecommerce.inventory.client.ProductClient;
import com.ecommerce.inventory.entity.Stock;
import com.ecommerce.inventory.mapper.StockMapper;
import com.ecommerce.inventory.service.StockService;
import com.ecommerce.inventory.service.impl.StockServiceImpl;
import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.dao.DuplicateKeyException;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class InventoryInitStockListenerTest {

    private static final long SKU_ID = 9_000_000_002L;
    private final ProductCreatedMessage message = JsonMapper.builder().build().readValue("""
            {"spuId":8000000001,"skuId":9000000002}
            """, ProductCreatedMessage.class);

    @Test
    void subscribesToProductCreatedWithInitGroup() {
        RocketMQMessageListener subscription = InventoryInitStockListener.class
                .getAnnotation(RocketMQMessageListener.class);

        assertThat(subscription).isNotNull();
        assertThat(subscription.topic()).isEqualTo("product-created");
        assertThat(subscription.consumerGroup()).isEqualTo("${spring.application.name}-init");
    }

    @Test
    void initializesOnlyTheCreatedSkuOnce() {
        StockService service = mock(StockService.class);

        new InventoryInitStockListener(service).onMessage(message);

        verify(service, only()).initializeStockIfAbsent(SKU_ID);
    }

    @Test
    void propagatesTheOriginalInitializationFailure() {
        StockService service = mock(StockService.class);
        IllegalStateException failure = new IllegalStateException("initialization failed");
        doThrow(failure).when(service).initializeStockIfAbsent(SKU_ID);
        InventoryInitStockListener listener = new InventoryInitStockListener(service);

        assertThatThrownBy(() -> listener.onMessage(message)).isSameAs(failure);
        verify(service, only()).initializeStockIfAbsent(SKU_ID);
    }

    @Test
    void propagatesTheOriginalDuplicateKeyWhenStockIsStillMissingAfterConflict() {
        StockMapper mapper = mock(StockMapper.class);
        DuplicateKeyException conflict = new DuplicateKeyException("duplicate SKU");
        when(mapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(null);
        when(mapper.insert(any(Stock.class))).thenThrow(conflict);
        StockService service = new StockServiceImpl(mapper, mock(ProductClient.class));
        InventoryInitStockListener listener = new InventoryInitStockListener(service);

        assertThatThrownBy(() -> listener.onMessage(message)).isSameAs(conflict);

        ArgumentCaptor<Stock> inserted = ArgumentCaptor.forClass(Stock.class);
        InOrder order = inOrder(mapper);
        order.verify(mapper).selectOne(any(LambdaQueryWrapper.class));
        order.verify(mapper).insert(inserted.capture());
        order.verify(mapper).selectOne(any(LambdaQueryWrapper.class));
        verifyNoMoreInteractions(mapper);
        assertThat(inserted.getValue().getSkuId()).isEqualTo(SKU_ID);
    }
}

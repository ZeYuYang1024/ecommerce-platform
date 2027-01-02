package com.ecommerce.warehouse.service.impl;

import com.ecommerce.common.constant.WarehouseStockMode;
import com.ecommerce.common.dto.WarehouseStockChangedMessage;
import com.ecommerce.common.outbox.OutboxService;
import com.ecommerce.common.result.BusinessException;
import com.ecommerce.warehouse.common.WarehouseErrorCode;
import com.ecommerce.warehouse.entity.PhysicalStock;
import com.ecommerce.warehouse.entity.Warehouse;
import com.ecommerce.warehouse.mapper.PhysicalStockMapper;
import com.ecommerce.warehouse.mapper.WarehouseMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class StockAdjustmentEventTest {

    @Mock
    private PhysicalStockMapper stockMapper;
    @Mock
    private WarehouseMapper warehouseMapper;
    @Mock
    private OutboxService outboxService;
    @InjectMocks
    private StockServiceImpl service;

    @BeforeEach
    void setUp() {
        Warehouse warehouse = new Warehouse();
        warehouse.setId(1L);
        warehouse.setStockMode(WarehouseStockMode.MANAGED);
        warehouse.setStatus(1);
        when(warehouseMapper.selectById(1L)).thenReturn(warehouse);

        PhysicalStock stock = new PhysicalStock();
        stock.setId(100L);
        stock.setWarehouseId(1L);
        stock.setSkuId(200L);
        stock.setBinId(10L);
        stock.setQuantity(50);
        stock.setLockedQty(8);
        stock.setAvailableQty(42);
        when(stockMapper.selectOne(any())).thenReturn(stock);
    }

    @Test
    void shouldPreserveLockedStockAndEnqueueOneNegativeAdjustment() {
        LocalDateTime before = LocalDateTime.now();
        service.reconcileCount(1L, 200L, 10L, 50, 43);
        LocalDateTime after = LocalDateTime.now();

        verify(warehouseMapper).selectById(1L);
        verify(stockMapper).selectOne(any());
        ArgumentCaptor<PhysicalStock> update = ArgumentCaptor.forClass(PhysicalStock.class);
        verify(stockMapper).updateById(update.capture());
        PhysicalStock row = update.getValue();
        assertThat(row.getId()).isEqualTo(100L);
        assertThat(row.getQuantity()).isEqualTo(43);
        assertThat(row.getAvailableQty()).isEqualTo(35);
        assertThat(row.getLockedQty()).isEqualTo(8);

        ArgumentCaptor<WarehouseStockChangedMessage> event =
                ArgumentCaptor.forClass(WarehouseStockChangedMessage.class);
        verify(outboxService).enqueue(eq("physical_stock"), eq("100"),
                eq("warehouse-stock-changed"), event.capture());
        verifyNoMoreInteractions(warehouseMapper, stockMapper, outboxService);

        WarehouseStockChangedMessage message = event.getValue();
        assertThat(message.getWarehouseId()).isEqualTo(1L);
        assertThat(message.getSkuId()).isEqualTo(200L);
        assertThat(message.getPhysicalQty()).isEqualTo(43);
        assertThat(message.getAvailableQty()).isEqualTo(35);
        assertThat(message.getLockedQty()).isEqualTo(8);
        assertThat(message.getChangeType()).isEqualTo("ADJUST");
        assertThat(message.getChangeQty()).isEqualTo(-7);
        assertThat(message.getOccurredAt()).isBetween(before, after);
    }

    @ParameterizedTest
    @CsvSource({"50, 7", "49, 43"})
    void shouldRejectInvalidCountWithoutWritingOrEnqueuing(int expected, int actual) {
        BusinessException error = assertThrows(BusinessException.class,
                () -> service.reconcileCount(1L, 200L, 10L, expected, actual));

        assertThat(error.getErrorCode()).isEqualTo(WarehouseErrorCode.CHECK_STOCK_CHANGED);
        verify(warehouseMapper).selectById(1L);
        verify(stockMapper).selectOne(any());
        verifyNoMoreInteractions(warehouseMapper, stockMapper);
        verifyNoInteractions(outboxService);
    }
}

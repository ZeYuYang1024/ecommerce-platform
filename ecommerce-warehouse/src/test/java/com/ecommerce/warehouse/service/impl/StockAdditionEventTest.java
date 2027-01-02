package com.ecommerce.warehouse.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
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
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class StockAdditionEventTest {

    @Mock
    private PhysicalStockMapper stocks;
    @Mock
    private WarehouseMapper warehouses;
    @Mock
    private OutboxService outbox;
    @InjectMocks
    private StockServiceImpl service;

    @BeforeEach
    void setUp() {
        Warehouse warehouse = new Warehouse();
        warehouse.setId(1L);
        warehouse.setStockMode(WarehouseStockMode.MANAGED);
        warehouse.setStatus(1);
        when(warehouses.selectById(1L)).thenReturn(warehouse);
    }

    @Test
    void enqueuesRereadSnapshotAndAdditionDeltaAfterUpdate() {
        when(stocks.selectOne(any(LambdaQueryWrapper.class))).thenReturn(stock(50, 45, 5));
        when(stocks.update(isNull(), any(UpdateWrapper.class))).thenReturn(1);
        when(stocks.selectById(100L)).thenReturn(stock(83, 72, 11));

        service.addStock(1L, 200L, 10L, 20);

        InOrder order = inOrder(stocks, outbox);
        order.verify(stocks).update(isNull(), any(UpdateWrapper.class));
        order.verify(stocks).selectById(100L);
        verifyAddition(order, "100", 83, 72, 11);
    }

    @Test
    void initializesNewStockAndEnqueuesWithGeneratedId() {
        when(stocks.selectOne(any(LambdaQueryWrapper.class))).thenReturn(null);
        when(stocks.insert(any(PhysicalStock.class))).thenAnswer(invocation -> {
            PhysicalStock row = invocation.getArgument(0);
            assertThat(row.getWarehouseId()).isEqualTo(1L);
            assertThat(row.getSkuId()).isEqualTo(200L);
            assertThat(row.getBinId()).isEqualTo(10L);
            assertThat(row.getQuantity()).isEqualTo(20);
            assertThat(row.getAvailableQty()).isEqualTo(20);
            assertThat(row.getLockedQty()).isZero();
            assertThat(row.getSafetyStock()).isZero();
            row.setId(321L);
            return 1;
        });

        service.addStock(1L, 200L, 10L, 20);

        InOrder order = inOrder(stocks, outbox);
        order.verify(stocks).insert(any(PhysicalStock.class));
        verifyAddition(order, "321", 20, 20, 0);
    }

    @Test
    void rejectsConcurrentUpdateWithoutEnqueuing() {
        when(stocks.selectOne(any(LambdaQueryWrapper.class))).thenReturn(stock(50, 45, 5));
        when(stocks.update(isNull(), any(UpdateWrapper.class))).thenReturn(0);

        BusinessException error = assertThrows(BusinessException.class,
                () -> service.addStock(1L, 200L, 10L, 20));

        assertThat(error.getErrorCode()).isEqualTo(WarehouseErrorCode.STOCK_CONCURRENT_UPDATE);
        verifyNoInteractions(outbox);
    }

    private void verifyAddition(InOrder order, String id, int total, int available, int locked) {
        ArgumentCaptor<WarehouseStockChangedMessage> event =
                ArgumentCaptor.forClass(WarehouseStockChangedMessage.class);
        order.verify(outbox).enqueue(eq("physical_stock"), eq(id),
                eq("warehouse-stock-changed"), event.capture());
        verifyNoMoreInteractions(outbox);

        WarehouseStockChangedMessage message = event.getValue();
        assertThat(message.getWarehouseId()).isEqualTo(1L);
        assertThat(message.getSkuId()).isEqualTo(200L);
        assertThat(message.getPhysicalQty()).isEqualTo(total);
        assertThat(message.getAvailableQty()).isEqualTo(available);
        assertThat(message.getLockedQty()).isEqualTo(locked);
        assertThat(message.getChangeType()).isEqualTo("ADD");
        assertThat(message.getChangeQty()).isEqualTo(20);
        assertThat(message.getOccurredAt()).isNotNull();
    }

    private PhysicalStock stock(int total, int available, int locked) {
        PhysicalStock row = new PhysicalStock();
        row.setId(100L);
        row.setWarehouseId(1L);
        row.setSkuId(200L);
        row.setBinId(10L);
        row.setQuantity(total);
        row.setAvailableQty(available);
        row.setLockedQty(locked);
        return row;
    }
}

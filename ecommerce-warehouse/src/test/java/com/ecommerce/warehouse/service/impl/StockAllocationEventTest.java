package com.ecommerce.warehouse.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.ecommerce.common.dto.WarehouseStockChangedMessage;
import com.ecommerce.common.outbox.OutboxService;
import com.ecommerce.common.result.BusinessException;
import com.ecommerce.warehouse.common.WarehouseErrorCode;
import com.ecommerce.warehouse.entity.PhysicalStock;
import com.ecommerce.warehouse.mapper.OutboundStockAllocationMapper;
import com.ecommerce.warehouse.mapper.PhysicalStockMapper;
import com.ecommerce.warehouse.mapper.WarehouseMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

class StockAllocationEventTest {

    private final OutboundStockAllocationMapper allocations = mock(OutboundStockAllocationMapper.class);
    private final PhysicalStockMapper stocks = mock(PhysicalStockMapper.class);
    private final WarehouseMapper warehouses = mock(WarehouseMapper.class);
    private final OutboxService outbox = mock(OutboxService.class);
    private final StockServiceImpl service = new StockServiceImpl(allocations, stocks, warehouses, outbox);

    @Test
    void locksOnlyRequiredBinsAndEnqueuesEachRereadBeforeNextUpdate() {
        when(stocks.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(
                snapshot(101L, 11L, 5, 3, 2),
                snapshot(102L, 12L, 9, 6, 3),
                snapshot(103L, 13L, 8, 8, 0)));
        when(stocks.update(isNull(), any(UpdateWrapper.class))).thenReturn(1);
        when(stocks.selectById(101L)).thenReturn(snapshot(101L, 11L, 5, 0, 5));
        when(stocks.selectById(102L)).thenReturn(snapshot(102L, 12L, 9, 2, 7));

        service.allocateOutboundStock(7L, 71L, 31L, null, 7);

        InOrder order = inOrder(stocks, allocations, outbox);
        order.verify(stocks).selectList(any(LambdaQueryWrapper.class));
        int first = verifyLock(order, 101L, 3, 5, 0, 5);
        int second = verifyLock(order, 102L, 4, 9, 2, 7);
        assertThat(first + second).isEqualTo(7);
        verifyNoMoreInteractions(stocks, allocations, outbox, warehouses);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, -1})
    void rejectsNonPositiveQuantityBeforeQuery(int quantity) {
        assertAllocationError(quantity, WarehouseErrorCode.STOCK_LOCK_FAILED);
        verifyNoInteractions(stocks, allocations, outbox, warehouses);
    }

    @Test
    void rejectsEmptyStockAfterQueryOnly() {
        when(stocks.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of());

        assertAllocationError(7, WarehouseErrorCode.INSUFFICIENT_STOCK);

        verify(stocks).selectList(any(LambdaQueryWrapper.class));
        verifyNoMoreInteractions(stocks, allocations, outbox, warehouses);
    }

    @Test
    void stopsImmediatelyWhenFirstUpdateAffectsZeroRows() {
        when(stocks.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(
                snapshot(101L, 11L, 5, 3, 2),
                snapshot(102L, 12L, 9, 6, 3)));
        when(stocks.update(isNull(), any(UpdateWrapper.class))).thenReturn(0);

        assertAllocationError(7, WarehouseErrorCode.STOCK_CONCURRENT_UPDATE);

        InOrder order = inOrder(stocks);
        order.verify(stocks).selectList(any(LambdaQueryWrapper.class));
        order.verify(stocks).update(isNull(), any(UpdateWrapper.class));
        verifyNoMoreInteractions(stocks, allocations, outbox, warehouses);
    }

    private void assertAllocationError(int quantity, WarehouseErrorCode expected) {
        BusinessException error = assertThrows(BusinessException.class,
                () -> service.allocateOutboundStock(7L, 71L, 31L, null, quantity));
        assertThat(error.getErrorCode()).isEqualTo(expected);
    }

    private int verifyLock(InOrder order, long stockId, int take, int physical, int available, int locked) {
        ArgumentCaptor<WarehouseStockChangedMessage> event = ArgumentCaptor.forClass(WarehouseStockChangedMessage.class);
        order.verify(stocks).update(isNull(), any(UpdateWrapper.class));
        order.verify(allocations).insert(71L, stockId, take);
        order.verify(stocks).selectById(stockId);
        order.verify(outbox).enqueue(eq("physical_stock"), eq(Long.toString(stockId)),
                eq("warehouse-stock-changed"), event.capture());

        WarehouseStockChangedMessage message = event.getValue();
        assertThat(message.getChangeType()).isEqualTo("LOCK");
        assertThat(message.getChangeQty()).isEqualTo(take);
        assertThat(message.getWarehouseId()).isEqualTo(7L);
        assertThat(message.getSkuId()).isEqualTo(31L);
        assertThat(message.getPhysicalQty()).isEqualTo(physical);
        assertThat(message.getAvailableQty()).isEqualTo(available);
        assertThat(message.getLockedQty()).isEqualTo(locked);
        assertThat(message.getOccurredAt()).isNotNull();
        return message.getChangeQty();
    }

    private PhysicalStock snapshot(long stockId, long binId, int physical, int available, int locked) {
        PhysicalStock stock = new PhysicalStock();
        stock.setId(stockId);
        stock.setBinId(binId);
        stock.setWarehouseId(7L);
        stock.setSkuId(31L);
        stock.setQuantity(physical);
        stock.setAvailableQty(available);
        stock.setLockedQty(locked);
        return stock;
    }
}

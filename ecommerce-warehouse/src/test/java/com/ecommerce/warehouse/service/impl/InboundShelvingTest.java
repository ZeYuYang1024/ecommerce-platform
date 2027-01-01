package com.ecommerce.warehouse.service.impl;

import com.ecommerce.common.result.BusinessException;
import com.ecommerce.warehouse.common.InboundStatus;
import com.ecommerce.warehouse.common.WarehouseErrorCode;
import com.ecommerce.warehouse.dto.request.ShelveInboundRequest;
import com.ecommerce.warehouse.dto.request.ShelveInboundRequest.Placement;
import com.ecommerce.warehouse.entity.InboundOrder;
import com.ecommerce.warehouse.entity.InboundOrderItem;
import com.ecommerce.warehouse.entity.WarehouseBin;
import com.ecommerce.warehouse.mapper.InboundOrderItemMapper;
import com.ecommerce.warehouse.mapper.InboundOrderMapper;
import com.ecommerce.warehouse.mapper.WarehouseBinMapper;
import com.ecommerce.warehouse.mapper.WarehouseMapper;
import com.ecommerce.warehouse.service.StockService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class InboundShelvingTest {
    private static final Placement A = new Placement(101L, 51L);
    private static final Placement B = new Placement(102L, 52L);

    @Mock private InboundOrderMapper orders;
    @Mock private InboundOrderItemMapper items;
    @Mock private WarehouseMapper warehouses;
    @Mock private WarehouseBinMapper bins;
    @Mock private StockService stock;
    @InjectMocks private InboundServiceImpl service;

    @Test
    void shelvesByItemIdUsingReceivedQuantitiesAndRejectsReplay() {
        var order = receivedOrderWithTwoItems();
        when(bins.selectById(51L)).thenReturn(bin(51L, 1L));
        when(bins.selectById(52L)).thenReturn(bin(52L, 1L));
        var request = new ShelveInboundRequest(List.of(B, A));

        service.confirmShelved(10L, request);

        var writes = inOrder(items, stock, orders);
        writes.verify(items).updateById(argThat((InboundOrderItem row) ->
                A.itemId().equals(row.getId()) && A.binId().equals(row.getBinId())));
        writes.verify(stock).addStock(1L, 201L, 51L, 7);
        writes.verify(items).updateById(argThat((InboundOrderItem row) ->
                B.itemId().equals(row.getId()) && B.binId().equals(row.getBinId())));
        writes.verify(stock).addStock(1L, 202L, 52L, 13);
        writes.verify(orders).updateById(order);
        assertThat(order.getStatus()).isEqualTo(InboundStatus.COMPLETED);

        // The next lock returns the same order, now completed.
        assertRejected(request, WarehouseErrorCode.INVALID_STATUS_TRANSITION);
        verify(orders, times(2)).selectOne(any());
        verify(items).selectList(any());
        verifyNoMoreInteractions(items, stock, orders);
    }

    @Test
    void rejectsRepeatedItemEvenWhenDistinctIdsCoverAllItems() {
        receivedOrderWithTwoItems();
        rejectBeforeBinLookup(WarehouseErrorCode.INBOUND_PLACEMENT_REQUIRED, A, B, A);
    }

    @Test
    void rejectsTooFewPlacements() {
        receivedOrderWithTwoItems();
        rejectBeforeBinLookup(WarehouseErrorCode.INBOUND_PLACEMENT_REQUIRED, A);
    }

    @Test
    void rejectsEmptyItemsEvenWithEmptyPlacements() {
        receivedOrderWith(List.of());
        rejectBeforeBinLookup(WarehouseErrorCode.INBOUND_PLACEMENT_REQUIRED);
    }

    @Test
    void rejectsMissingFirstItemDespiteMatchingPlacementCount() {
        receivedOrderWithTwoItems();
        rejectBeforeBinLookup(WarehouseErrorCode.BIN_NOT_FOUND, B, new Placement(999L, 53L));
    }

    @Test
    void rejectsMissingFirstBin() {
        receivedOrderWithTwoItems();
        when(bins.selectById(51L)).thenReturn(null);
        rejectWithoutWrites(WarehouseErrorCode.BIN_NOT_FOUND, A, B);
        verify(bins).selectById(51L);
    }

    @Test
    void rejectsFirstBinFromAnotherWarehouse() {
        receivedOrderWithTwoItems();
        when(bins.selectById(51L)).thenReturn(bin(51L, 2L));
        rejectWithoutWrites(WarehouseErrorCode.BIN_NOT_FOUND, A, B);
        verify(bins).selectById(51L);
    }

    @Test
    void rejectsMissingInboundOrder() {
        when(orders.selectOne(any())).thenReturn(null);
        rejectBeforeBinLookup(WarehouseErrorCode.INBOUND_NOT_FOUND, A, B);
        verifyNoInteractions(items);
    }

    private void rejectBeforeBinLookup(WarehouseErrorCode code, Placement... placements) {
        rejectWithoutWrites(code, placements);
        verifyNoInteractions(bins);
    }

    private void rejectWithoutWrites(WarehouseErrorCode code, Placement... placements) {
        assertRejected(new ShelveInboundRequest(List.of(placements)), code);
        verifyNoInteractions(stock);
        // MockitoExtension's strict stubs account for the configured reads only.
        verifyNoMoreInteractions(items, orders);
    }

    private void assertRejected(ShelveInboundRequest request, WarehouseErrorCode code) {
        var error = assertThrows(BusinessException.class, () -> service.confirmShelved(10L, request));
        assertThat(error.getErrorCode().getCode()).isEqualTo(code.getCode());
    }

    private InboundOrder receivedOrderWithTwoItems() {
        return receivedOrderWith(List.of(item(101L, 201L, 10, 7), item(102L, 202L, 20, 13)));
    }

    private InboundOrder receivedOrderWith(List<InboundOrderItem> rows) {
        var order = new InboundOrder();
        order.setId(10L);
        order.setWarehouseId(1L);
        order.setStatus(InboundStatus.RECEIVED);
        when(orders.selectOne(any())).thenReturn(order);
        when(items.selectList(any())).thenReturn(rows);
        return order;
    }

    private InboundOrderItem item(long id, long sku, int planned, int received) {
        var item = new InboundOrderItem();
        item.setId(id);
        item.setInboundId(10L);
        item.setSkuId(sku);
        item.setQuantity(planned);
        item.setReceivedQty(received);
        return item;
    }

    private WarehouseBin bin(long id, long warehouseId) {
        var bin = new WarehouseBin();
        bin.setId(id);
        bin.setWarehouseId(warehouseId);
        return bin;
    }
}

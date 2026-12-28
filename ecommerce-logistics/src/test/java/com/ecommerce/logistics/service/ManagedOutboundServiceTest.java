package com.ecommerce.logistics.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.ecommerce.common.result.Result;
import com.ecommerce.logistics.client.OrderClient;
import com.ecommerce.logistics.client.WarehouseClient;
import com.ecommerce.logistics.common.ShippingStatus;
import com.ecommerce.logistics.entity.ShippingOrder;
import com.ecommerce.logistics.mapper.ShippingOrderItemMapper;
import com.ecommerce.logistics.mapper.ShippingOrderMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static com.ecommerce.logistics.common.ManagedOutboundState.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class ManagedOutboundServiceTest {
    private final ShippingOrderMapper shipments = mock(ShippingOrderMapper.class);
    private final WarehouseClient warehouse = mock(WarehouseClient.class);
    private final OrderClient order = mock(OrderClient.class);
    private final ShippingOrder locked = new ShippingOrder();
    private final ManagedOutboundService service = new ManagedOutboundService(shipments,
            mock(ShippingOrderItemMapper.class), warehouse, order,
            new TransactionTemplate(mock(PlatformTransactionManager.class)));

    @BeforeEach
    void pendingCancellation() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), ShippingOrder.class);
        ShippingOrder candidate = new ShippingOrder();
        candidate.setId(11L);
        locked.setId(11L);
        locked.setOrderId(22L);
        locked.setShippingNo("SHIP-11");
        locked.setShippingStatus(ShippingStatus.PENDING);
        locked.setOutboundState(CANCELLING);
        when(shipments.selectList(any())).thenReturn(List.of(candidate));
        when(shipments.lockById(11L)).thenReturn(locked);
    }

    @Test
    void acceptedCancellationLeavesClaimPending() {
        when(warehouse.cancelUnshipped(11L)).thenReturn(Result.ok(true));

        assertThat(pollUpdate()).containsEntry("shipping_status", ShippingStatus.CANCELLED)
                .containsEntry("outbound_state", RELEASING_CLAIM)
                .containsEntry("outbound_error", null).containsEntry("outbound_retry_at", null);
        verify(warehouse).cancelUnshipped(11L);
        verifyNoMoreInteractions(warehouse, order);
    }

    @Test
    void alreadyShippedKeepsClaimAndShippingStatus() {
        when(warehouse.cancelUnshipped(11L)).thenReturn(Result.ok(false));

        assertThat(pollUpdate()).containsEntry("outbound_state", CREATED)
                .containsEntry("outbound_error", "仓库已出库，无法取消")
                .containsEntry("outbound_retry_at", null).doesNotContainKey("shipping_status");
        verify(warehouse).cancelUnshipped(11L);
        verifyNoMoreInteractions(warehouse, order);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void failedReleaseWaitsThenRetriesOnlyRelease(boolean throwsException) {
        locked.setShippingStatus(ShippingStatus.CANCELLED);
        locked.setOutboundState(RELEASING_CLAIM);
        var release = when(order.releaseCancelledShipping(22L, "SHIP-11"));
        if (throwsException) {
            release.thenThrow(new IllegalStateException("超时")).thenReturn(Result.ok());
        } else {
            release.thenReturn(Result.fail(409, "释放失败")).thenReturn(Result.ok());
        }

        LocalDateTime earliest = LocalDateTime.now().plusSeconds(30);
        var failed = pollUpdate();
        LocalDateTime latest = LocalDateTime.now().plusSeconds(30);
        assertThat(failed).containsEntry("outbound_state", RELEASING_CLAIM)
                .containsEntry("outbound_error", throwsException ? "超时" : "释放失败")
                .doesNotContainKey("shipping_status");
        LocalDateTime retry = (LocalDateTime) failed.get("outbound_retry_at");
        assertThat(retry).isBetween(earliest, latest);
        verify(order).releaseCancelledShipping(22L, "SHIP-11");
        verifyNoMoreInteractions(order, warehouse);

        // A stale candidate is still returned, but the locked row now has a future deadline.
        locked.setOutboundError((String) failed.get("outbound_error"));
        locked.setOutboundRetryAt(retry);
        clearInvocations(shipments, order);
        service.processPending();
        verify(shipments).selectList(any());
        verify(shipments).lockById(11L);
        verifyNoMoreInteractions(shipments, warehouse, order);

        locked.setOutboundRetryAt(LocalDateTime.now().minusSeconds(1));
        assertThat(pollUpdate()).containsEntry("outbound_state", CANCELLED)
                .containsEntry("outbound_error", null).containsEntry("outbound_retry_at", null)
                .doesNotContainKey("shipping_status");
        verify(order).releaseCancelledShipping(22L, "SHIP-11");
        verifyNoMoreInteractions(order, warehouse);
    }

    private Map<String, Object> pollUpdate() {
        clearInvocations(shipments);
        service.processPending();
        ArgumentCaptor<LambdaUpdateWrapper<ShippingOrder>> update = ArgumentCaptor.captor();
        verify(shipments).update(isNull(), update.capture());
        var wrapper = update.getValue();
        Map<String, Object> fields = new HashMap<>();
        for (String assignment : wrapper.getSqlSet().split(",")) {
            String[] parts = assignment.split("=", 2);
            if (!parts[1].startsWith("#{")) continue; // raw version increment
            String key = parts[1].substring(parts[1].lastIndexOf('.') + 1, parts[1].length() - 1);
            assertThat(wrapper.getParamNameValuePairs()).containsKey(key);
            fields.put(parts[0], wrapper.getParamNameValuePairs().get(key));
        }
        return fields;
    }
}

package com.ecommerce.order.fulfillment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.ecommerce.common.constant.OrderStatus;
import com.ecommerce.common.result.BusinessException;
import com.ecommerce.common.result.Result;
import com.ecommerce.order.aftersale.interop.RefundShippingInterlock;
import com.ecommerce.order.client.LogisticsClient;
import com.ecommerce.order.client.WarehouseShipmentClient;
import com.ecommerce.order.client.dto.FulfillmentSummaryVO;
import com.ecommerce.order.common.OrderErrorCode;
import com.ecommerce.order.entity.AfterSale;
import com.ecommerce.order.entity.Order;
import com.ecommerce.order.fulfillment.evidence.ShippingEvidence;
import com.ecommerce.order.fulfillment.evidence.ShippingEvidenceFixture;
import com.ecommerce.order.mapper.AfterSaleMapper;
import com.ecommerce.order.mapper.OrderMapper;
import com.ecommerce.order.mapper.ShippingClaimMapper;

import org.junit.jupiter.api.Test;
import org.springframework.scheduling.annotation.Scheduled;

import java.util.List;

class OrderFulfillmentTest {
    @Test
    void scheduledCleanupContinuesAfterOneFailedEvidenceLookup() throws Exception {
        var claims = mock(ShippingClaimMapper.class);
        var logistics = mock(LogisticsClient.class);
        var warehouse = mock(WarehouseShipmentClient.class);
        var first = new ShippingClaimMapper.Claim(1L, "UNAVAILABLE", null, false);
        var second = new ShippingClaimMapper.Claim(2L, "EXPIRED", null, false);
        var summary = new FulfillmentSummaryVO();
        summary.setOrderId(2L);
        summary.setShippingCount(0);
        when(claims.findExpired()).thenReturn(List.of(first, second));
        when(logistics.getFulfillmentSummary(List.of(1L))).thenReturn(Result.fail(503, "offline"));
        when(logistics.getFulfillmentSummary(List.of(2L))).thenReturn(Result.ok(List.of(summary)));
        var cleanup = ShippingEvidenceFixture.cleanup(claims, logistics, warehouse);

        var schedule =
                ShippingClaimCleanupJob.class.getMethod("cleanup").getAnnotation(Scheduled.class);
        assertThat(schedule.fixedDelayString())
                .isEqualTo("${after-sale.shipping-claim-cleanup-ms:60000}");
        new ShippingClaimCleanupJob(cleanup).cleanup();

        var order = inOrder(claims, logistics, warehouse);
        order.verify(claims).findExpired();
        order.verify(logistics).getFulfillmentSummary(List.of(1L));
        order.verify(logistics).getFulfillmentSummary(List.of(2L));
        order.verify(claims).releaseExpired(2L, "EXPIRED");
        order.verifyNoMoreInteractions();
    }

    @Test
    void blocksShippingWhileTheRefundIsBeingProcessed() {
        var orders = mock(OrderMapper.class);
        var cases = mock(AfterSaleMapper.class);
        var shippingClaims = mock(ShippingClaimMapper.class);
        var shippingEvidence = mock(ShippingEvidence.class);
        var claims =
                new OrderFulfillmentClaims(
                        orders,
                        shippingClaims,
                        shippingEvidence,
                        new RefundShippingInterlock(cases));

        var order = new Order();
        order.setStatus(OrderStatus.PAID);
        order.setInventoryReserved(true);
        var application = new AfterSale();
        application.setStatus(AfterSale.Status.REFUNDING);
        when(orders.selectOne(any())).thenReturn(order);
        when(cases.selectOne(any())).thenReturn(application);

        assertThatThrownBy(() -> claims.claim(1L, "SHIP-1", 10L, false))
                .isInstanceOf(BusinessException.class)
                .extracting(error -> ((BusinessException) error).getErrorCode())
                .isEqualTo(OrderErrorCode.AFTER_SALE_BLOCKS_SHIPPING);
        verify(shippingClaims, never()).claim(any(), any(), any(), anyBoolean());
    }
}

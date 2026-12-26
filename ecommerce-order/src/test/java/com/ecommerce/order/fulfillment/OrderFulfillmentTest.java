package com.ecommerce.order.fulfillment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.ecommerce.common.result.Result;
import com.ecommerce.order.client.LogisticsClient;
import com.ecommerce.order.client.WarehouseShipmentClient;
import com.ecommerce.order.client.dto.FulfillmentSummaryVO;
import com.ecommerce.order.mapper.ShippingClaimMapper;
import com.ecommerce.order.service.ShippingClaimReaper;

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
        var reaper = new ShippingClaimReaper(claims, logistics, warehouse);

        var schedule =
                ShippingClaimCleanupJob.class.getMethod("cleanup").getAnnotation(Scheduled.class);
        assertThat(schedule.fixedDelayString())
                .isEqualTo("${after-sale.shipping-claim-cleanup-ms:60000}");
        new ShippingClaimCleanupJob(reaper).cleanup();

        var order = inOrder(claims, logistics, warehouse);
        order.verify(claims).findExpired();
        order.verify(logistics).getFulfillmentSummary(List.of(1L));
        order.verify(logistics).getFulfillmentSummary(List.of(2L));
        order.verify(claims).releaseExpired(2L, "EXPIRED");
        order.verifyNoMoreInteractions();
    }
}

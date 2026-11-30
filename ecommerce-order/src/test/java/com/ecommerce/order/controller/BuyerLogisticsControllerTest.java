package com.ecommerce.order.controller;

import com.ecommerce.common.result.Result;
import com.ecommerce.order.client.LogisticsClient;
import com.ecommerce.order.client.dto.ShippingOrderLookupVO;
import com.ecommerce.order.client.dto.TrackingVO;
import com.ecommerce.order.dto.response.OrderVO;
import com.ecommerce.order.service.OrderService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class BuyerLogisticsControllerTest {
    @Mock private OrderService orderService;
    @Mock private LogisticsClient logisticsClient;
    @InjectMocks private BuyerLogisticsController controller;

    @Test
    void getTrackingShouldVerifyBuyerOrderBeforeLoadingTracking() {
        OrderVO order = new OrderVO();
        order.setId(42L);
        ShippingOrderLookupVO shipping = new ShippingOrderLookupVO();
        shipping.setId(72L);
        TrackingVO tracking = new TrackingVO();
        when(orderService.getOrderByOrderNo(9L, "ORD-1")).thenReturn(order);
        when(logisticsClient.getShippingByOrderId(42L)).thenReturn(Result.ok(shipping));
        when(logisticsClient.getTrackingByShippingId(72L)).thenReturn(Result.ok(tracking));

        Result<TrackingVO> result = controller.getTracking(9L, "ORD-1");

        assertThat(result.getCode()).isEqualTo(200);
        assertThat(result.getData()).isSameAs(tracking);
        verify(orderService).getOrderByOrderNo(9L, "ORD-1");
    }

    @Test
    void getTrackingShouldReturnNotFoundWhenOrderHasNoShipment() {
        OrderVO order = new OrderVO();
        order.setId(42L);
        when(orderService.getOrderByOrderNo(9L, "ORD-1")).thenReturn(order);
        when(logisticsClient.getShippingByOrderId(42L)).thenReturn(Result.fail(404, "shipping not found"));

        Result<TrackingVO> result = controller.getTracking(9L, "ORD-1");

        assertThat(result.getCode()).isEqualTo(404);
        verify(logisticsClient, never()).getTrackingByShippingId(72L);
    }
}

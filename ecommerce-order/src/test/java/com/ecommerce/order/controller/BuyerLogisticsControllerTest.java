package com.ecommerce.order.controller;

import com.ecommerce.common.result.Result;
import com.ecommerce.order.client.LogisticsClient;
import com.ecommerce.order.client.dto.ShippingOrderLookupVO;
import com.ecommerce.order.client.dto.TrackingVO;
import com.ecommerce.order.entity.Order;
import com.ecommerce.order.lifecycle.policy.OrderPaymentWindow;
import com.ecommerce.order.mapper.OrderItemMapper;
import com.ecommerce.order.mapper.OrderMapper;
import com.ecommerce.order.query.OrderQueriesFixture;
import com.ecommerce.order.query.view.OrderViews;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThat;
import java.time.Duration;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class BuyerLogisticsControllerTest {
    @Mock private OrderMapper orders;
    @Mock private OrderItemMapper items;
    @Mock private LogisticsClient logisticsClient;
    private BuyerLogisticsController controller;

    @BeforeEach
    void setUp() {
        controller = new BuyerLogisticsController(OrderQueriesFixture.create(orders, items, logisticsClient, null,
                new OrderViews(new OrderPaymentWindow(Duration.ofMinutes(30)))));
        Order order = new Order();
        order.setId(42L);
        order.setUserId(9L);
        when(orders.selectOne(any())).thenReturn(order);
        when(orders.selectById(42L)).thenReturn(order);
    }

    @Test
    void getTrackingShouldVerifyBuyerOrderBeforeLoadingTracking() {
        ShippingOrderLookupVO shipping = new ShippingOrderLookupVO();
        shipping.setId(72L);
        TrackingVO tracking = new TrackingVO();
        when(logisticsClient.getShippingByOrderId(42L)).thenReturn(Result.ok(shipping));
        when(logisticsClient.getTrackingByShippingId(72L)).thenReturn(Result.ok(tracking));

        Result<TrackingVO> result = controller.getTracking(9L, "ORD-1");

        assertThat(result.getCode()).isEqualTo(200);
        assertThat(result.getData()).isSameAs(tracking);
        var reads = inOrder(orders, logisticsClient);
        reads.verify(orders).selectOne(any());
        reads.verify(orders).selectById(42L);
        reads.verify(logisticsClient).getShippingByOrderId(42L);
        reads.verify(logisticsClient).getTrackingByShippingId(72L);
    }

    @Test
    void getTrackingShouldReturnNotFoundWhenOrderHasNoShipment() {
        when(logisticsClient.getShippingByOrderId(42L)).thenReturn(Result.fail(404, "shipping not found"));

        Result<TrackingVO> result = controller.getTracking(9L, "ORD-1");

        assertThat(result.getCode()).isEqualTo(404);
        verify(logisticsClient, never()).getTrackingByShippingId(72L);
    }
}

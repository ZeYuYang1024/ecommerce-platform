package com.ecommerce.order.controller;

import com.ecommerce.common.config.JacksonConfig;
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
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import tools.jackson.databind.json.JsonMapper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class BuyerLogisticsControllerTest {
    private static final long ORDER_ID = 9007199254740993L;
    private static final long SHIPPING_ID = 9007199254740995L;

    @Mock private OrderMapper orders;
    @Mock private OrderItemMapper items;
    @Mock private LogisticsClient logisticsClient;
    private BuyerLogisticsController controller;

    @BeforeEach
    void setUp() {
        controller = new BuyerLogisticsController(OrderQueriesFixture.create(orders, items, logisticsClient, null,
                new OrderViews(new OrderPaymentWindow(Duration.ofMinutes(30)))));
        Order order = new Order();
        order.setId(ORDER_ID);
        order.setUserId(9L);
        when(orders.selectOne(any())).thenReturn(order);
        when(orders.selectById(ORDER_ID)).thenReturn(order);
    }

    @Test
    void getTrackingShouldVerifyBuyerOrderBeforeLoadingTracking() throws Exception {
        var method = LogisticsClient.class.getMethod("getShippingByOrderId", Long.class);
        assertThat(method.getAnnotation(GetMapping.class).value())
                .containsExactly("/api/v1/internal/logistics/shipping/by-order/{orderId}");
        var variable = method.getParameters()[0].getAnnotation(PathVariable.class);
        assertThat(variable.value()).isEqualTo("orderId");
        assertThat(variable.required()).isTrue();

        var sample = Path.of(System.getProperty("basedir", "."), "..", "ecommerce-logistics",
                "src/test/resources/contracts/shipping-by-order-v1.json");
        Result<ShippingOrderLookupVO> shipping;
        try (var context = new AnnotationConfigApplicationContext(JacksonConfig.class)) {
            var mapper = context.getBean(JsonMapper.class);
            shipping = mapper.readValue(Files.readAllBytes(sample), mapper.constructType(method.getGenericReturnType()));
        }
        assertThat(shipping.getCode()).isEqualTo(200);
        assertThat(shipping.getData().getId()).isEqualTo(SHIPPING_ID);

        TrackingVO tracking = new TrackingVO();
        when(logisticsClient.getShippingByOrderId(ORDER_ID)).thenReturn(shipping);
        when(logisticsClient.getTrackingByShippingId(SHIPPING_ID)).thenReturn(Result.ok(tracking));

        Result<TrackingVO> result = controller.getTracking(9L, "ORD-1");

        assertThat(result.getCode()).isEqualTo(200);
        assertThat(result.getData()).isSameAs(tracking);
        var reads = inOrder(orders, logisticsClient);
        reads.verify(orders).selectOne(any());
        reads.verify(orders).selectById(ORDER_ID);
        reads.verify(logisticsClient).getShippingByOrderId(ORDER_ID);
        reads.verify(logisticsClient).getTrackingByShippingId(SHIPPING_ID);
    }

    @Test
    void getTrackingShouldReturnNotFoundWhenOrderHasNoShipment() {
        when(logisticsClient.getShippingByOrderId(ORDER_ID)).thenReturn(Result.fail(404, "shipping not found"));

        Result<TrackingVO> result = controller.getTracking(9L, "ORD-1");

        assertThat(result.getCode()).isEqualTo(404);
        verify(logisticsClient, never()).getTrackingByShippingId(any());
    }
}

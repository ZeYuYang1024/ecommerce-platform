package com.ecommerce.order.controller;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ecommerce.common.dto.SkuBatchVO;
import com.ecommerce.common.exception.GlobalExceptionHandler;
import com.ecommerce.order.checkout.OrderCheckout;
import com.ecommerce.order.dto.request.CreateOrderRequest;
import com.ecommerce.order.dto.response.OrderSummaryVO;
import com.ecommerce.order.client.ProductSpuClient;
import com.ecommerce.order.dto.response.OrderVO;
import com.ecommerce.order.entity.Order;
import com.ecommerce.order.entity.OrderItem;
import com.ecommerce.order.mapper.OrderItemMapper;
import com.ecommerce.order.mapper.OrderMapper;
import com.ecommerce.order.internalapi.OrderInternalApi;
import com.ecommerce.order.internalapi.OrderInternalApiFixture;
import com.ecommerce.order.lifecycle.policy.OrderPaymentWindow;
import com.ecommerce.order.query.OrderQueries;
import com.ecommerce.order.query.scope.OrderMerchantScope;
import com.ecommerce.order.lifecycle.OrderLifecycle;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class OrderControllerTest {

    @Mock
    private OrderLifecycle lifecycle;

    @Mock
    private OrderCheckout checkout;

    @Mock
    private OrderQueries queries;

    private OrderInternalApi internalApi;

    @Mock
    private OrderMapper orderMapper;

    @Mock
    private OrderItemMapper orderItemMapper;

    @Mock
    private ProductSpuClient productSpuClient;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        internalApi = spy(OrderInternalApiFixture.create(orderMapper, orderItemMapper, productSpuClient,
                new OrderMerchantScope(orderItemMapper, productSpuClient), new OrderPaymentWindow(Duration.ofMinutes(30))));
        mockMvc = MockMvcBuilders.standaloneSetup(new OrderController(checkout, lifecycle, queries),
                        new OrderInternalController(internalApi))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test
    void shouldListMerchantOrderNosForInternalUse() throws Exception {
        doReturn(List.of("ORD001", "ORD002")).when(internalApi).merchantOrderNumbers(100L);

        mockMvc.perform(get("/api/v1/internal/orders/merchant/order-nos")
                        .param("merchantId", "100"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data[0]").value("ORD001"))
                .andExpect(jsonPath("$.data[1]").value("ORD002"));

        verify(internalApi).merchantOrderNumbers(100L);
    }

    @Test
    void shouldListCurrentUserOrderSummaries() throws Exception {
        OrderSummaryVO summary = new OrderSummaryVO();
        summary.setOrderNo("ORD-SUM-001");
        summary.setStatus(1);
        summary.setStatusText("PAID");
        summary.setTotalAmount(new BigDecimal("88.50"));
        summary.setCreatedAt(LocalDateTime.of(2026, 5, 20, 9, 30));
        summary.setFirstItemName("Phone");
        summary.setItemCount(2);
        when(queries.buyerSummaries(88L, 3)).thenReturn(List.of(summary));

        mockMvc.perform(get("/api/v1/orders/summaries")
                        .header("X-User-Id", "88")
                        .param("limit", "3"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data[0].orderNo").value("ORD-SUM-001"))
                .andExpect(jsonPath("$.data[0].status").value(1))
                .andExpect(jsonPath("$.data[0].statusText").value("PAID"))
                .andExpect(jsonPath("$.data[0].itemCount").value(2))
                .andExpect(jsonPath("$.data[0].firstItemName").value("Phone"));

        verify(queries).buyerSummaries(88L, 3);
    }

    @Test
    void shouldFilterCurrentUserOrdersByStatus() throws Exception {
        when(queries.buyerOrders(88L, 1, 10, 0)).thenReturn(new Page<>(1, 10, 0));

        mockMvc.perform(get("/api/v1/orders")
                        .header("X-User-Id", "88")
                        .param("page", "1")
                        .param("size", "10")
                        .param("status", "0"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));

        verify(queries).buyerOrders(88L, 1, 10, 0);
    }

    @Test
    void shouldRecoverOrderByCheckoutRequestForCurrentBuyer() throws Exception {
        OrderVO order = new OrderVO();
        order.setOrderNo("ORD-NEW-001");
        when(checkout.recover(88L, "submit-ord-1")).thenReturn(order);

        mockMvc.perform(get("/api/v1/orders/checkout/submit-ord-1").header("X-User-Id", "88"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.orderNo").value("ORD-NEW-001"));
    }

    @Test
    void shouldCreateOrderWithOptionalPointsFields() throws Exception {
        OrderVO orderVO = new OrderVO();
        orderVO.setOrderNo("ORD-NEW-001");
        orderVO.setStatus(0);
        orderVO.setTotalAmount(new BigDecimal("88.50"));
        when(checkout.place(org.mockito.ArgumentMatchers.eq(88L), any(CreateOrderRequest.class)))
                .thenReturn(orderVO);

        mockMvc.perform(post("/api/v1/orders")
                        .header("X-User-Id", "88")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "receiverName": "receiver",
                                  "receiverPhone": "13800001111",
                                  "receiverAddress": "address",
                                  "usePoints": true,
                                  "pointsToUse": 120,
                                  "clientRequestId": "submit-ord-1",
                                  "items": [
                                    {
                                      "skuId": 1,
                                      "spuId": 11,
                                      "name": "Phone",
                                      "price": "88.50",
                                      "quantity": 1
                                    }
                                  ]
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.orderNo").value("ORD-NEW-001"))
                .andExpect(jsonPath("$.data.status").value(0));
    }

    @Test
    void shouldReturnFullInternalOrderPayloadByOrderNo() throws Exception {
        Order order = new Order();
        order.setId(101L);
        order.setOrderNo("ORD-INT-001");
        order.setUserId(88L);
        order.setOriginalAmount(new BigDecimal("258.80"));
        order.setTotalAmount(new BigDecimal("256.80"));
        order.setPointsUsed(200);
        order.setPointsDeductionAmount(new BigDecimal("2.00"));
        order.setPointsDeductionRatio(100);
        order.setStatus(1);
        when(orderMapper.selectOne(org.mockito.ArgumentMatchers.any())).thenReturn(order);

        mockMvc.perform(get("/api/v1/internal/orders/no/ORD-INT-001")
                        .param("userId", "88"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.id").value(101))
                .andExpect(jsonPath("$.data.orderNo").value("ORD-INT-001"))
                .andExpect(jsonPath("$.data.userId").value(88))
                .andExpect(jsonPath("$.data.totalAmount").value(256.80))
                .andExpect(jsonPath("$.data.originalAmount").value(258.80))
                .andExpect(jsonPath("$.data.pointsUsed").value(200))
                .andExpect(jsonPath("$.data.pointsDeductionAmount").value(2.00))
                .andExpect(jsonPath("$.data.pointsDeductionRatio").value(100))
                .andExpect(jsonPath("$.data.status").value(1));
    }

    @Test
    void shouldReturnShippingSnapshotByOrderId() throws Exception {
        Order order = new Order();
        order.setId(101L);
        order.setOrderNo("ORD-INT-001");
        order.setUserId(88L);
        order.setStatus(1);
        when(orderMapper.selectById(101L)).thenReturn(order);

        OrderItem item = new OrderItem();
        item.setId(1001L);
        item.setOrderId(101L);
        item.setSkuId(2001L);
        item.setQuantity(2);
        when(orderItemMapper.selectList(org.mockito.ArgumentMatchers.any())).thenReturn(List.of(item));
        SkuBatchVO sku = new SkuBatchVO();
        sku.setSkuId(2001L);
        sku.setSpuId(3001L);
        sku.setMerchantId(4001L);
        when(productSpuClient.batchQuerySkus(List.of(2001L)))
                .thenReturn(com.ecommerce.common.result.Result.ok(List.of(sku)));

        mockMvc.perform(get("/api/v1/internal/orders/101/shipping-snapshot"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.id").value(101))
                .andExpect(jsonPath("$.data.orderNo").value("ORD-INT-001"))
                .andExpect(jsonPath("$.data.userId").value(88))
                .andExpect(jsonPath("$.data.status").value(1))
                .andExpect(jsonPath("$.data.merchantId").value(4001))
                .andExpect(jsonPath("$.data.items[0].orderItemId").value(1001))
                .andExpect(jsonPath("$.data.items[0].skuId").value(2001))
                .andExpect(jsonPath("$.data.items[0].merchantId").value(4001))
                .andExpect(jsonPath("$.data.items[0].quantity").value(2));
    }

    @Test
    void shouldReturnShippingSnapshotForPlatformSkuWithoutMerchant() throws Exception {
        Order order = new Order();
        order.setId(101L);
        when(orderMapper.selectById(101L)).thenReturn(order);

        OrderItem item = new OrderItem();
        item.setId(1001L);
        item.setSkuId(2001L);
        when(orderItemMapper.selectList(any())).thenReturn(List.of(item));
        SkuBatchVO sku = new SkuBatchVO();
        sku.setSkuId(2001L);
        when(productSpuClient.batchQuerySkus(List.of(2001L)))
                .thenReturn(com.ecommerce.common.result.Result.ok(List.of(sku)));

        mockMvc.perform(get("/api/v1/internal/orders/101/shipping-snapshot"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.merchantId").doesNotExist())
                .andExpect(jsonPath("$.data.items[0].skuId").value(2001))
                .andExpect(jsonPath("$.data.items[0].merchantId").doesNotExist());
    }

    @Test
    void shouldRequireUserIdHeaderForOrderDetail() throws Exception {
        mockMvc.perform(get("/api/v1/orders/123"))
                .andExpect(status().isBadRequest());
    }
}

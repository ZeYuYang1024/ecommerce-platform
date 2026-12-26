package com.ecommerce.order.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ecommerce.common.dto.CheckoutCartLine;
import com.ecommerce.common.dto.OrderPaidMessage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ecommerce.common.dto.OrderInventoryMessage;
import com.ecommerce.common.dto.SeckillStockReleaseMessage;
import com.ecommerce.common.dto.CouponVerifyVO;
import com.ecommerce.common.dto.SkuBatchVO;
import com.ecommerce.common.dto.CompensationRefundRequest;
import com.ecommerce.common.outbox.OutboxQuery;
import com.ecommerce.common.outbox.OutboxSummary;
import com.ecommerce.common.outbox.OutboxService;
import com.ecommerce.common.result.BusinessException;
import com.ecommerce.common.result.Result;
import com.ecommerce.order.client.CartClient;
import com.ecommerce.order.client.CouponClient;
import com.ecommerce.order.client.LogisticsClient;
import com.ecommerce.order.client.MemberClient;
import com.ecommerce.order.client.ProductSpuClient;
import com.ecommerce.order.client.dto.FulfillmentSummaryVO;
import com.ecommerce.order.common.OrderErrorCode;
import com.ecommerce.order.dto.request.CreateOrderRequest;
import com.ecommerce.order.dto.response.OrderSummaryVO;
import com.ecommerce.order.dto.response.OutboxMessageVO;
import com.ecommerce.order.dto.response.OrderVO;
import com.ecommerce.order.entity.Order;
import com.ecommerce.order.entity.OrderItem;
import com.ecommerce.order.mapper.OrderItemMapper;
import com.ecommerce.order.mapper.OrderMapper;
import com.ecommerce.order.outbox.CouponReleaseOutboxService;
import feign.FeignException;
import feign.RetryableException;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OrderServiceImplTest {

    @Mock
    private OrderMapper orderMapper;

    @Mock
    private OrderItemMapper itemMapper;

    @Mock
    private ProductSpuClient productSpuClient;

    @Mock
    private CartClient cartClient;

    @Mock
    private CouponClient couponClient;

    @Mock
    private OutboxService outboxService;

    @Mock
    private CouponReleaseOutboxService couponReleaseOutboxService;

    @Mock
    private MemberClient memberClient;

    @Mock
    private LogisticsClient logisticsClient;

    @Mock
    private RocketMQTemplate rocketMQTemplate;

    private OrderServiceImpl service;

    private Order order;

    @BeforeEach
    void setUp() {
        service = OrderServiceFixture.create(orderMapper, itemMapper, productSpuClient, cartClient, couponClient,
                memberClient, logisticsClient, outboxService, couponReleaseOutboxService);
        order = new Order();
        order.setId(1L);
        order.setOrderNo("202605091200000001");
        order.setUserId(1L);
        order.setTotalAmount(new BigDecimal("6999.00"));
        order.setStatus(0);
        order.setReceiverName("receiver");
        order.setReceiverPhone("13800001111");
        order.setReceiverAddress("address");
    }

    @Nested
    class CreateTests {
        @Test
        void shouldIncludePersistedCouponOnIdempotentReplay() {
            order.setClientRequestId("checkout-1");
            order.setUserCouponId(900L);
            when(orderMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(order);
            CreateOrderRequest request = buildRequest(List.of(buildRequestItem(1L, 1, "99.00")));
            request.setClientRequestId("checkout-1");
            request.setUserCouponId(900L);
            order.setCheckoutFingerprint("736647d21d48520468e52aac0815a51146034c117b26c0ec7ebfb5dab8d3dbf9");
            when(itemMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(Collections.emptyList());

            OrderVO replay = service.createOrder(1L, request);

            assertThat(replay.getUserCouponId()).isEqualTo(900L);
            assertThat(replay.getOrderNo()).isEqualTo(order.getOrderNo());
            verify(productSpuClient, never()).batchQuerySkus(anyList());
            verify(couponClient, never()).verify(any());
            verify(couponClient, never()).use(any());
        }

        @Test
        void shouldReturnExistingCheckoutWithPersistedCouponWhenRetryOmitsCoupon() {
            order.setClientRequestId("checkout-1");
            order.setUserCouponId(900L);
            when(orderMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(order);
            CreateOrderRequest request = buildRequest(List.of(buildRequestItem(1L, 1, "99.00")));
            request.setClientRequestId("checkout-1");
            request.setUserCouponId(null);

            assertThatThrownBy(() -> service.createOrder(1L, request))
                    .isInstanceOf(BusinessException.class)
                    .extracting(e -> ((BusinessException) e).getErrorCode())
                    .isEqualTo(OrderErrorCode.CHECKOUT_CONFLICT);
        }

        @Test
        void shouldApplyAndConsumeCouponAtCheckout() {
            when(orderMapper.insert(any(Order.class))).thenReturn(1);
            when(itemMapper.insert(any(OrderItem.class))).thenReturn(1);
            SkuBatchVO first = buildSku(1L, 1L, "Product", "img-1", "25.00");
            first.setMerchantId(71L);
            SkuBatchVO second = buildSku(2L, 2L, "Product 2", "img-2", "20.00");
            second.setMerchantId(72L);
            SkuBatchVO third = buildSku(3L, 3L, "Product 3", "img-3", "15.00");
            third.setMerchantId(71L);
            SkuBatchVO platform = buildSku(4L, 4L, "Platform", "img-4", "15.00");
            when(productSpuClient.batchQuerySkus(anyList()))
                    .thenReturn(Result.ok(List.of(first, second, third, platform)));
            CouponVerifyVO verification = new CouponVerifyVO();
            verification.setValid(true);
            verification.setDiscount(new BigDecimal("20.00"));
            when(couponClient.verify(any())).thenReturn(Result.ok(verification));
            when(couponClient.use(any())).thenReturn(Result.ok());

            CreateOrderRequest request = buildRequest(List.of(buildRequestItem(1L, 2, "1.00"),
                    buildRequestItem(2L, 1, "1.00"), buildRequestItem(3L, 1, "1.00"), buildRequestItem(4L, 1, "1.00")));
            request.setUserCouponId(900L);

            OrderVO result = service.createOrder(1L, request);

            assertThat(result.getOriginalAmount()).isEqualByComparingTo("100.00");
            assertThat(result.getCouponDiscountAmount()).isEqualByComparingTo("20.00");
            assertThat(result.getTotalAmount()).isEqualByComparingTo("80.00");
            verify(couponClient).verify(argThat(check -> check.getOrderAmount().equals(new BigDecimal("100.00"))
                    && check.getMerchantSubtotals().equals(Map.of(71L, new BigDecimal("65.00"), 72L, new BigDecimal("20.00")))));
            verify(couponClient).use(argThat(use -> Long.valueOf(900L).equals(use.getUserCouponId())
                    && use.getOrderNo() != null));
        }

        @Test
        void shouldReleaseCouponWhenCheckoutTransactionRollsBackAfterCouponUse() {
            when(orderMapper.insert(any(Order.class))).thenReturn(1);
            when(itemMapper.insert(any(OrderItem.class))).thenReturn(1);
            when(productSpuClient.batchQuerySkus(anyList()))
                    .thenReturn(Result.ok(List.of(buildSku(1L, 1L, "Product", "img-1", "99.00"))));
            CouponVerifyVO verification = new CouponVerifyVO();
            verification.setValid(true);
            verification.setDiscount(BigDecimal.ZERO);
            when(couponClient.verify(any())).thenReturn(Result.ok(verification));
            when(couponClient.use(any())).thenReturn(Result.ok());

            CreateOrderRequest request = buildRequest(List.of(buildRequestItem(1L, 1, "99.00")));
            request.setUserCouponId(900L);
            TransactionSynchronizationManager.initSynchronization();
            try {
                service.createOrder(1L, request);
                TransactionSynchronizationManager.getSynchronizations().forEach(synchronization ->
                        synchronization.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK));
            } finally {
                TransactionSynchronizationManager.clearSynchronization();
            }

            verify(couponReleaseOutboxService).enqueue(eq(900L), anyString());
        }

        @Test
        void shouldCreateOrder() {
            when(orderMapper.insert(any(Order.class))).thenReturn(1);
            when(itemMapper.insert(any(OrderItem.class))).thenReturn(1);
            when(productSpuClient.batchQuerySkus(anyList()))
                    .thenReturn(Result.ok(List.of(buildSku(1L, 1L, "Product", "img-1", "99.00"))));

            CreateOrderRequest req = buildRequest(List.of(buildRequestItem(1L, 2, "99.00")));

            OrderVO vo = service.createOrder(1L, req);

            assertThat(vo.getOrderNo()).isNotBlank();
            assertThat(vo.getStatus()).isEqualTo(0);
            assertThat(vo.getTotalAmount()).isEqualByComparingTo("198.00");
            verify(outboxService).enqueue(eq("order"), anyString(), eq("order-created"), any(OrderInventoryMessage.class));
        }

        @Test
        void shouldRejectEmptyItems() {
            CreateOrderRequest req = new CreateOrderRequest();
            req.setItems(Collections.emptyList());

            assertThatThrownBy(() -> service.createOrder(1L, req))
                    .isInstanceOf(BusinessException.class)
                    .extracting(e -> ((BusinessException) e).getErrorCode().getCode())
                    .isEqualTo(OrderErrorCode.ORDER_ITEMS_EMPTY.getCode());
        }

        @Test
        void shouldUseTrustedSkuSnapshotWhenCreatingOrder() {
            when(orderMapper.insert(any(Order.class))).thenReturn(1);
            when(itemMapper.insert(any(OrderItem.class))).thenReturn(1);
            when(productSpuClient.batchQuerySkus(anyList()))
                    .thenReturn(Result.ok(List.of(buildSku(1L, 99L, "Trusted SKU", "trusted.png", "129.00"))));

            CreateOrderRequest req = buildRequest(List.of(buildRequestItem(1L, 2, "0.01")));
            req.getItems().getFirst().setSpuId(1L);
            req.getItems().getFirst().setName("Fake");
            req.getItems().getFirst().setImage("fake.png");

            OrderVO vo = service.createOrder(1L, req);

            assertThat(vo.getTotalAmount()).isEqualByComparingTo("258.00");
            verify(itemMapper).insert(argThat((OrderItem saved) ->
                    Long.valueOf(1L).equals(saved.getSkuId())
                            && Long.valueOf(99L).equals(saved.getSpuId())
                            && "Trusted SKU".equals(saved.getName())
                            && "trusted.png".equals(saved.getImage())
                            && saved.getPrice().compareTo(new BigDecimal("129.00")) == 0));
        }

        @Test
        void shouldPersistDistinctVariantNamesAndReuseThemOnCheckoutReplay() {
            SkuBatchVO red = buildSku(1L, 99L, "标准款", "red.png", "129.00");
            red.setSpuName(" 衬衫 ");
            red.setSpec("{\" 颜色 \":\" 红色 \",\"尺码\":0,\"有帽\":false,\"空白\":\" \",\"对象\":{},\"空值\":null}");
            SkuBatchVO blue = buildSku(2L, 99L, "标准款", "blue.png", "129.00");
            blue.setSpuName("衬衫");
            blue.setSpec("{\"颜色\":\"蓝色\"}");
            SkuBatchVO green = buildSku(3L, 99L, " ", "green.png", "129.00");
            green.setSpuName("衬衫");
            green.setSpec("{\"颜色\":\"绿色\"}");
            when(productSpuClient.batchQuerySkus(List.of(1L, 2L, 3L)))
                    .thenReturn(Result.ok(List.of(red, blue, green)));
            CreateOrderRequest request = buildRequest(List.of(buildRequestItem(1L, 1, "0.01"),
                    buildRequestItem(2L, 1, "0.01"), buildRequestItem(3L, 1, "0.01")));
            request.setClientRequestId("variant-checkout");

            service.createOrder(1L, request);

            ArgumentCaptor<Order> savedOrder = ArgumentCaptor.forClass(Order.class);
            verify(orderMapper).insert(savedOrder.capture());
            ArgumentCaptor<OrderItem> savedItems = ArgumentCaptor.forClass(OrderItem.class);
            verify(itemMapper, times(3)).insert(savedItems.capture());
            List<String> expectedNames = List.of("衬衫 · 标准款 · 颜色：红色 · 尺码：0 · 有帽：false",
                    "衬衫 · 标准款 · 颜色：蓝色", "衬衫 · 颜色：绿色");
            assertThat(savedItems.getAllValues()).extracting(OrderItem::getName).containsExactlyElementsOf(expectedNames);

            when(orderMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(savedOrder.getValue());
            when(itemMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(savedItems.getAllValues());
            red.setSpec("{\"颜色\":\"紫色\"}");

            OrderVO replay = service.createOrder(1L, request);

            assertThat(replay.getItems()).extracting(OrderVO.OrderItemVO::getName).containsExactlyElementsOf(expectedNames);
            verify(productSpuClient, times(1)).batchQuerySkus(anyList());
            verify(orderMapper, times(1)).insert(any(Order.class));
            verify(itemMapper, times(3)).insert(any(OrderItem.class));
        }

        @ParameterizedTest
        @NullAndEmptySource
        @ValueSource(strings = {" ", "{坏数据", "{}", "[]", "null", "{\"颜色\":\"红色\"} true"})
        void shouldFallBackToTrustedNamesWhenSpecsAreUnavailable(String spec) {
            SkuBatchVO named = buildSku(1L, 99L, "标准款", "image.png", "129.00");
            named.setSpuName("衬衫");
            named.setSpec(spec);
            SkuBatchVO unnamed = buildSku(2L, 99L, " ", "image.png", "129.00");
            unnamed.setSpuName("衬衫");
            unnamed.setSpec(spec);
            SkuBatchVO withoutNames = buildSku(3L, 100L, null, "image.png", "129.00");
            withoutNames.setSpec(spec);
            when(productSpuClient.batchQuerySkus(List.of(1L, 2L, 3L)))
                    .thenReturn(Result.ok(List.of(named, unnamed, withoutNames)));

            service.createOrder(1L, buildRequest(List.of(buildRequestItem(1L, 1, "0.01"),
                    buildRequestItem(2L, 1, "0.01"), buildRequestItem(3L, 1, "0.01"))));

            ArgumentCaptor<OrderItem> savedItems = ArgumentCaptor.forClass(OrderItem.class);
            verify(itemMapper, times(3)).insert(savedItems.capture());
            assertThat(savedItems.getAllValues()).extracting(OrderItem::getName)
                    .containsExactly("标准款", "衬衫 · 规格 2", "规格 3");
        }

        @Test
        void shouldBoundLongVariantNamesAndKeepSamePrefixSkusDistinct() {
            String commonPrefix = "🧵".repeat(260);
            SkuBatchVO red = buildSku(1L, 99L, "标准款", "red.png", "129.00");
            red.setSpec("{\"款式\":\"" + commonPrefix + "红色\"}");
            SkuBatchVO blue = buildSku(2L, 99L, "标准款", "blue.png", "129.00");
            blue.setSpec("{\"款式\":\"" + commonPrefix + "蓝色\"}");
            when(productSpuClient.batchQuerySkus(List.of(1L, 2L))).thenReturn(Result.ok(List.of(red, blue)));

            service.createOrder(1L, buildRequest(List.of(buildRequestItem(1L, 1, "0.01"),
                    buildRequestItem(2L, 1, "0.01"))));

            ArgumentCaptor<OrderItem> savedItems = ArgumentCaptor.forClass(OrderItem.class);
            verify(itemMapper, times(2)).insert(savedItems.capture());
            assertThat(savedItems.getAllValues()).allSatisfy(item -> {
                String name = item.getName();
                assertThat(name).startsWith("标准款 · 款式：🧵").endsWith("…（SKU " + item.getSkuId() + "）");
                assertThat(name.codePointCount(0, name.length())).isEqualTo(256);
                assertThat(name.codePoints().anyMatch(value -> value >= Character.MIN_SURROGATE
                        && value <= Character.MAX_SURROGATE)).isFalse();
            });
        }

        @Test
        void shouldFailOrderCreationWhenOutboxEnqueueFails() {
            when(orderMapper.insert(any(Order.class))).thenReturn(1);
            when(itemMapper.insert(any(OrderItem.class))).thenReturn(1);
            when(productSpuClient.batchQuerySkus(anyList()))
                    .thenReturn(Result.ok(List.of(buildSku(1L, 1L, "Product", "img-1", "99.00"))));
            doThrow(new RuntimeException("persist outbox failed")).when(outboxService)
                    .enqueue(eq("order"), anyString(), eq("order-created"), any(OrderInventoryMessage.class));

            CreateOrderRequest req = buildRequest(List.of(buildRequestItem(1L, 1, "99.00")));

            assertThatThrownBy(() -> service.createOrder(1L, req))
                    .isInstanceOf(RuntimeException.class)
                    .hasMessageContaining("persist outbox failed");
        }

        @Test
        void shouldEnqueueSingleInventoryMessageForWholeOrder() {
            when(orderMapper.insert(any(Order.class))).thenReturn(1);
            when(itemMapper.insert(any(OrderItem.class))).thenReturn(1);
            when(productSpuClient.batchQuerySkus(anyList())).thenReturn(Result.ok(List.of(
                    buildSku(1L, 11L, "A", "a.png", "10.00"),
                    buildSku(2L, 22L, "B", "b.png", "20.00"))));

            CreateOrderRequest req = buildRequest(List.of(
                    buildRequestItem(1L, 2, "0.01"),
                    buildRequestItem(2L, 1, "0.01")));

            service.createOrder(1L, req);

            verify(outboxService, times(1)).enqueue(eq("order"), anyString(), eq("order-created"),
                    argThat((OrderInventoryMessage message) ->
                            message != null
                                    && message.getItems() != null
                                    && message.getItems().size() == 2
                                    && message.getItems().stream().anyMatch(i ->
                                    Long.valueOf(1L).equals(i.getSkuId()) && Integer.valueOf(2).equals(i.getQuantity()))
                                    && message.getItems().stream().anyMatch(i ->
                                    Long.valueOf(2L).equals(i.getSkuId()) && Integer.valueOf(1).equals(i.getQuantity()))));
        }

        @Test
        void shouldAttachTransactionMetadataToInventoryMessage() {
            when(orderMapper.insert(any(Order.class))).thenReturn(1);
            when(itemMapper.insert(any(OrderItem.class))).thenReturn(1);
            when(productSpuClient.batchQuerySkus(anyList()))
                    .thenReturn(Result.ok(List.of(buildSku(1L, 11L, "A", "a.png", "10.00"))));

            CreateOrderRequest req = buildRequest(List.of(buildRequestItem(1L, 2, "0.01")));

            service.createOrder(1L, req);

            verify(outboxService).enqueue(eq("order"), anyString(), eq("order-created"),
                    argThat((OrderInventoryMessage message) ->
                            message != null
                                    && message.getTransactionId() != null
                                    && !message.getTransactionId().isBlank()
                                    && message.getIdempotencyKey() != null
                                    && !message.getIdempotencyKey().isBlank()));
        }

        @Test
        void shouldNotSendMqDirectlyFromCreateOrder() {
            when(orderMapper.insert(any(Order.class))).thenReturn(1);
            when(itemMapper.insert(any(OrderItem.class))).thenReturn(1);
            when(productSpuClient.batchQuerySkus(anyList()))
                    .thenReturn(Result.ok(List.of(buildSku(1L, 1L, "Product", "img-1", "99.00"))));

            CreateOrderRequest req = buildRequest(List.of(buildRequestItem(1L, 1, "99.00")));

            service.createOrder(1L, req);

            verify(outboxService).enqueue(eq("order"), anyString(), eq("order-created"), any(OrderInventoryMessage.class));
            verify(rocketMQTemplate, never()).syncSend(eq("order-created"), any(OrderInventoryMessage.class));
        }
    }

    @ParameterizedTest
    @ValueSource(classes = {FeignException.InternalServerError.class, RetryableException.class})
    void cartFailureAllowsRetryOfOnlyThePurchasedQuantity(Class<? extends FeignException> failureType) {
        when(orderMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(order);
        when(orderMapper.selectById(1L)).thenReturn(order);
        OrderItem item = new OrderItem();
        item.setOrderId(1L);
        item.setSkuId(42L);
        item.setQuantity(1);
        when(itemMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(item));

        var requested = List.of(new CheckoutCartLine(42L, 2, "first", 0L),
                new CheckoutCartLine(43L, 1, "second", 0L));
        var purchased = List.of(new CheckoutCartLine(42L, 1, "first", 0L));
        when(cartClient.removePurchased(1L, 1L, purchased))
                .thenThrow(failureType)
                .thenReturn(Result.ok());

        Result<Void> failure = service.cleanPurchasedCartItems(1L, order.getOrderNo(), requested);
        assertThat(failure.getCode()).isEqualTo(503);
        assertThat(failure.getMessage()).contains("请重试");
        assertThat(service.cleanPurchasedCartItems(1L, order.getOrderNo(), requested).getCode()).isEqualTo(200);
        verify(cartClient, times(2)).removePurchased(1L, 1L, purchased);
    }

    @Nested
    class QueryTests {
        @Test
        void shouldGetOrderWithItems() {
            when(orderMapper.selectById(1L)).thenReturn(order);
            OrderItem historicalItem = new OrderItem();
            historicalItem.setOrderId(1L);
            historicalItem.setName(" 旧订单名称 ");
            when(itemMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(historicalItem));
            when(logisticsClient.getFulfillmentSummary(List.of(1L)))
                    .thenReturn(Result.ok(List.of(buildFulfillmentSummary(1L, "WAITING_SHIP", "待发货"))));

            OrderVO vo = service.getOrder(1L, 1L);

            assertThat(vo.getOrderNo()).isEqualTo("202605091200000001");
            assertThat(vo.getStatusText()).isNotBlank();
            assertThat(vo.getFulfillmentStatus()).isEqualTo("WAITING_SHIP");
            assertThat(vo.getFulfillmentStatusText()).isEqualTo("待发货");
            assertThat(vo.getItems()).extracting(OrderVO.OrderItemVO::getName).containsExactly(" 旧订单名称 ");
            verify(productSpuClient, never()).batchQuerySkus(anyList());
        }

        @Test
        void shouldRejectOrderAccessForDifferentUser() {
            order.setUserId(9L);
            when(orderMapper.selectById(1L)).thenReturn(order);

            assertThatThrownBy(() -> service.getOrder(1L, 1L))
                    .isInstanceOf(BusinessException.class)
                    .extracting(e -> ((BusinessException) e).getErrorCode())
                    .isEqualTo(OrderErrorCode.ORDER_FORBIDDEN);
        }

        @Test
        void shouldThrowWhenOrderNotFound() {
            when(orderMapper.selectById(999L)).thenReturn(null);

            assertThatThrownBy(() -> service.getOrder(1L, 999L))
                    .isInstanceOf(BusinessException.class);
        }

        @Test
        void shouldListUserOrdersWithPagination() {
            Page<Order> mockPage = new Page<>(1, 10, 1);
            mockPage.setRecords(Collections.singletonList(order));
            when(orderMapper.selectPage(any(Page.class), any(LambdaQueryWrapper.class))).thenReturn(mockPage);
            when(logisticsClient.getFulfillmentSummary(List.of(1L)))
                    .thenReturn(Result.ok(List.of(buildFulfillmentSummary(1L, "DISPATCHED", "已发货"))));

            Page<OrderVO> result = service.listByUser(1L, 1, 10);

            assertThat(result.getRecords()).hasSize(1);
            assertThat(result.getTotal()).isEqualTo(1);
            assertThat(result.getRecords().getFirst().getFulfillmentStatus()).isEqualTo("DISPATCHED");
        }

        @Test
        void shouldListUserOrderSummariesWithCompactItemPreview() {
            order.setCreatedAt(LocalDateTime.of(2026, 5, 20, 10, 15));
            Page<Order> mockPage = new Page<>(1, 2, 1);
            mockPage.setRecords(Collections.singletonList(order));
            OrderItem firstItem = new OrderItem();
            firstItem.setOrderId(1L);
            firstItem.setName("Phone");
            firstItem.setQuantity(1);
            OrderItem secondItem = new OrderItem();
            secondItem.setOrderId(1L);
            secondItem.setName("Case");
            secondItem.setQuantity(2);
            when(orderMapper.selectPage(any(Page.class), any(LambdaQueryWrapper.class))).thenReturn(mockPage);
            when(itemMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(firstItem, secondItem));

            List<OrderSummaryVO> result = service.listSummariesByUser(1L, 2);

            assertThat(result).hasSize(1);
            assertThat(result.getFirst().getOrderNo()).isEqualTo("202605091200000001");
            assertThat(result.getFirst().getStatusText()).isNotBlank();
            assertThat(result.getFirst().getFirstItemName()).isEqualTo("Phone");
            assertThat(result.getFirst().getItemCount()).isEqualTo(3);
        }

        @Test
        void shouldSkipItemLookupWhenListingEmptyUserOrderSummaries() {
            Page<Order> mockPage = new Page<>(1, 5, 0);
            mockPage.setRecords(Collections.emptyList());
            when(orderMapper.selectPage(any(Page.class), any(LambdaQueryWrapper.class))).thenReturn(mockPage);

            List<OrderSummaryVO> result = service.listSummariesByUser(1L, 5);

            assertThat(result).isEmpty();
            verify(itemMapper, never()).selectList(any(LambdaQueryWrapper.class));
        }
    }

    @Nested
    class CancelTests {
        @Test
        void shouldCancelPendingOrderAndEnqueueReleaseMessage() {
            order.setPointsReservationNo("PR-CANCEL-1");
            order.setSeckillItemId(71L);
            when(orderMapper.selectById(1L)).thenReturn(order);
            when(orderMapper.transitionStatus(1L, 0, 4)).thenReturn(true);
            when(itemMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(Collections.emptyList());

            service.cancelOrder(1L, 1L);

            verify(orderMapper).transitionStatus(1L, 0, 4);
            verify(outboxService).enqueue(eq("order"), eq("202605091200000001"), eq("order-cancelled"),
                    any(OrderInventoryMessage.class));
            verify(outboxService).enqueue(eq("order"), eq("202605091200000001"), eq("seckill-stock-release"),
                    any(SeckillStockReleaseMessage.class));
            verify(memberClient, never()).releasePoints(anyString(), any());
        }

        @Test
        void shouldRejectCancelNonPending() {
            order.setStatus(1);
            when(orderMapper.selectById(1L)).thenReturn(order);

            assertThatThrownBy(() -> service.cancelOrder(1L, 1L))
                    .isInstanceOf(BusinessException.class)
                    .extracting(e -> ((BusinessException) e).getErrorCode())
                    .isEqualTo(OrderErrorCode.ORDER_NOT_PENDING);
        }

        @Test
        void shouldNotReleaseInventoryOrPointsIfPaymentWinsTheStatusUpdate() {
            order.setPointsReservationNo("PR-RACE");
            when(orderMapper.selectById(1L)).thenReturn(order);
            when(orderMapper.transitionStatus(1L, 0, 4)).thenReturn(false);

            assertThatThrownBy(() -> service.cancelOrder(1L, 1L))
                    .isInstanceOf(BusinessException.class)
                    .extracting(e -> ((BusinessException) e).getErrorCode())
                    .isEqualTo(OrderErrorCode.ORDER_NOT_PENDING);
            verify(outboxService, never()).enqueue(anyString(), anyString(), anyString(), any());
            verify(memberClient, never()).releasePoints(anyString(), any());
        }

        @Test
        void shouldRejectCancelForDifferentUser() {
            order.setUserId(9L);
            when(orderMapper.selectById(1L)).thenReturn(order);

            assertThatThrownBy(() -> service.cancelOrder(1L, 1L))
                    .isInstanceOf(BusinessException.class)
                    .extracting(e -> ((BusinessException) e).getErrorCode())
                    .isEqualTo(OrderErrorCode.ORDER_FORBIDDEN);
        }
    }

    @Nested
    class TransactionTests {
        @Test
        void shouldCancelPendingOrderWhenInventoryCompensationMessageArrives() {
            order.setStatus(0);
            when(orderMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(order);
            when(orderMapper.transitionStatus(1L, 0, 4)).thenReturn(true);

            service.applyInventoryCompensation(new OrderPaidMessage("202605091200000001", 4, LocalDateTime.now()));

            verify(orderMapper).transitionStatus(1L, 0, 4);
        }

        @Test
        void shouldRequestRefundWhenInventoryFailsAfterPaymentConfirmation() {
            order.setStatus(1);
            when(orderMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(order);
            when(orderMapper.transitionStatus(1L, 1, 4)).thenReturn(true);

            service.applyInventoryCompensation(new OrderPaidMessage("202605091200000001", 4, LocalDateTime.now()));

            verify(orderMapper).transitionStatus(1L, 1, 4);
            verify(outboxService).enqueue(eq("order"), eq(order.getOrderNo()),
                    eq(CompensationRefundRequest.TOPIC), any(CompensationRefundRequest.class));
        }

        @Test
        void latePaymentOnCancelledOrderRequestsCompensationRefund() {
            order.setStatus(4);
            when(orderMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(order);

            assertThat(service.confirmPayment(order, new OrderPaidMessage(order.getOrderNo(), 1, LocalDateTime.now())))
                    .isFalse();

            verify(outboxService).enqueue(eq("order"), eq(order.getOrderNo()),
                    eq(CompensationRefundRequest.TOPIC), any(CompensationRefundRequest.class));
        }
    }

    @Nested
    class AdminAndBoundaryTests {
        @Test
        void shouldListAllAdminOrdersWithPagination() {
            Page<Order> mockPage = new Page<>(1, 10, 1);
            mockPage.setRecords(Collections.singletonList(order));
            when(orderMapper.selectPage(any(Page.class), any(LambdaQueryWrapper.class))).thenReturn(mockPage);

            Page<OrderVO> result = service.listAll(1, 10, 0);

            assertThat(result.getRecords()).hasSize(1);
        }

        @Test
        void shouldListForRecon() {
            order.setCreatedAt(LocalDateTime.now());
            when(orderMapper.selectList(any(LambdaQueryWrapper.class)))
                    .thenReturn(Collections.singletonList(order));

            List<Order> orders = service.listForRecon(null, null);

            assertThat(orders).hasSize(1);
        }

        @Test
        void shouldCreateOrderWithMultipleItems() {
            when(orderMapper.insert(any(Order.class))).thenReturn(1);
            when(itemMapper.insert(any(OrderItem.class))).thenReturn(1);
            when(productSpuClient.batchQuerySkus(anyList())).thenReturn(Result.ok(List.of(
                    buildSku(1L, 1L, "A", "a.png", "10.00"),
                    buildSku(2L, 1L, "B", "b.png", "20.00"),
                    buildSku(3L, 2L, "C", "c.png", "0.01"))));

            CreateOrderRequest req = buildRequest(List.of(
                    buildRequestItem(1L, 1, "10.00"),
                    buildRequestItem(2L, 3, "20.00"),
                    buildRequestItem(3L, 100, "0.01")));

            OrderVO vo = service.createOrder(1L, req);

            assertThat(vo.getTotalAmount()).isEqualByComparingTo("71.00");
        }

        @Test
        void shouldCreateOrderWithSingleLargeQuantity() {
            when(orderMapper.insert(any(Order.class))).thenReturn(1);
            when(itemMapper.insert(any(OrderItem.class))).thenReturn(1);
            when(productSpuClient.batchQuerySkus(anyList()))
                    .thenReturn(Result.ok(List.of(buildSku(1L, 1L, "Bulk", "bulk.png", "1.00"))));

            CreateOrderRequest req = buildRequest(List.of(buildRequestItem(1L, 9999, "1.00")));

            assertThat(service.createOrder(1L, req).getTotalAmount()).isEqualByComparingTo("9999.00");
        }

        @Test
        void shouldShowRefundedStatusText() {
            order.setStatus(5);
            when(orderMapper.selectById(1L)).thenReturn(order);
            when(itemMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(Collections.emptyList());

            assertThat(service.getOrder(1L, 1L).getStatusText()).isEqualTo("REFUNDED");
        }

        @Test
        void shouldRejectManualRefundedStatusTransition() {
            order.setStatus(1);
            when(orderMapper.selectById(1L)).thenReturn(order);

            assertThatThrownBy(() -> service.updateStatus(1L, 5, "super_admin", null))
                    .isInstanceOf(BusinessException.class)
                    .extracting(e -> ((BusinessException) e).getErrorCode())
                    .isEqualTo(OrderErrorCode.ORDER_FORBIDDEN);
        }

        @Test
        void shouldRejectManualUpdateFromPaidToShipped() {
            order.setStatus(1);
            when(orderMapper.selectById(1L)).thenReturn(order);

            assertThatThrownBy(() -> service.updateStatus(1L, 2, "super_admin", null))
                    .isInstanceOf(BusinessException.class)
                    .extracting(e -> ((BusinessException) e).getErrorCode())
                    .isEqualTo(OrderErrorCode.ORDER_FORBIDDEN);

            verify(orderMapper, never()).transitionStatus(any(), anyInt(), anyInt());
        }

        @Test
        void shouldRejectManualUpdateFromShippedToCompleted() {
            order.setStatus(2);
            when(orderMapper.selectById(1L)).thenReturn(order);

            assertThatThrownBy(() -> service.updateStatus(1L, 3, "super_admin", null))
                    .isInstanceOf(BusinessException.class)
                    .extracting(e -> ((BusinessException) e).getErrorCode())
                    .isEqualTo(OrderErrorCode.ORDER_FORBIDDEN);

            verify(orderMapper, never()).transitionStatus(any(), anyInt(), anyInt());
        }

        @Test
        void shouldRejectInvalidStatusTransitionFromPendingToCompleted() {
            order.setStatus(0);
            when(orderMapper.selectById(1L)).thenReturn(order);

            assertThatThrownBy(() -> service.updateStatus(1L, 3, "super_admin", null))
                    .isInstanceOf(BusinessException.class);

            verify(orderMapper, never()).transitionStatus(any(), anyInt(), anyInt());
        }

        @Test
        void shouldRejectMerchantStatusUpdateForOrderOutsideMerchantScope() {
            when(orderMapper.selectById(1L)).thenReturn(order);
            when(productSpuClient.getSpuIdsByMerchant(100L)).thenReturn(Result.ok(List.of(10L)));
            OrderItem foreignItem = new OrderItem();
            foreignItem.setOrderId(1L);
            foreignItem.setSpuId(99L);
            when(itemMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(foreignItem));

            assertThatThrownBy(() -> service.updateStatus(1L, 3, "merchant", 100L))
                    .isInstanceOf(BusinessException.class);

            verify(orderMapper, never()).transitionStatus(any(), anyInt(), anyInt());
        }

        @Test
        void shouldListOrderOutboxMessagesFromSharedOutbox() {
            Page<com.ecommerce.common.outbox.OutboxMessage> page = new Page<>(1, 10, 1);
            com.ecommerce.common.outbox.OutboxMessage message = new com.ecommerce.common.outbox.OutboxMessage();
            message.setId(1001L);
            message.setAggregateId("ORD-1");
            message.setTopic("order-created");
            message.setStatus(3);
            message.setRetryCount(2);
            message.setCreatedAt(LocalDateTime.of(2026, 5, 28, 13, 0));
            page.setRecords(List.of(message));
            when(outboxService.queryMessages(any(OutboxQuery.class), eq(1), eq(10))).thenReturn(page);

            Page<OutboxMessageVO> result = service.listOutbox(new OutboxQuery("order", "order-created", 3, "ORD-1"), 1, 10);

            assertThat(result.getRecords()).hasSize(1);
            assertThat(result.getRecords().getFirst().getTopic()).isEqualTo("order-created");
            verify(outboxService).queryMessages(argThat(query ->
                    "order".equals(query.getAggregateType())
                            && "order-created".equals(query.getTopic())
                            && Integer.valueOf(3).equals(query.getStatus())
                            && "ORD-1".equals(query.getAggregateId())), eq(1), eq(10));
        }

        @Test
        void shouldRetryOrderOutboxMessage() {
            when(outboxService.retryMessage(1001L)).thenReturn(true);

            int affected = service.retryOutboxMessage(1001L);

            assertThat(affected).isEqualTo(1);
            verify(outboxService).retryMessage(1001L);
        }

        @Test
        void shouldReturnZeroWhenOrderOutboxMessageRetryDidNothing() {
            when(outboxService.retryMessage(1002L)).thenReturn(false);

            int affected = service.retryOutboxMessage(1002L);

            assertThat(affected).isZero();
            verify(outboxService).retryMessage(1002L);
        }

        @Test
        void shouldRetryOrderOutboxBatch() {
            when(outboxService.retryBatch(any(OutboxQuery.class), eq(20))).thenReturn(2);

            int affected = service.retryOutboxBatch(new OutboxQuery("order", "order-created", 3, "ORD-2"), 20);

            assertThat(affected).isEqualTo(2);
            verify(outboxService).retryBatch(argThat(query ->
                    "order".equals(query.getAggregateType())
                            && "order-created".equals(query.getTopic())
                            && Integer.valueOf(3).equals(query.getStatus())
                            && "ORD-2".equals(query.getAggregateId())), eq(20));
        }

        @Test
        void shouldReturnOrderOutboxSummary() {
            when(outboxService.summarize(any(OutboxQuery.class))).thenReturn(new OutboxSummary(1, 0, 2, 3));

            OutboxSummary summary = service.getOutboxSummary(new OutboxQuery("order", "order-created", 3, "ORD-3"));

            assertThat(summary.getPendingCount()).isEqualTo(1);
            assertThat(summary.getFailedCount()).isEqualTo(3);
            verify(outboxService).summarize(argThat(query ->
                    "order".equals(query.getAggregateType())
                            && "order-created".equals(query.getTopic())
                            && Integer.valueOf(3).equals(query.getStatus())
                            && "ORD-3".equals(query.getAggregateId())));
        }
    }

    private CreateOrderRequest buildRequest(List<CreateOrderRequest.OrderItemRequest> items) {
        CreateOrderRequest req = new CreateOrderRequest();
        req.setReceiverName("receiver");
        req.setReceiverPhone("13800001111");
        req.setReceiverAddress("address");
        req.setItems(items);
        return req;
    }

    private CreateOrderRequest.OrderItemRequest buildRequestItem(Long skuId, int quantity, String price) {
        CreateOrderRequest.OrderItemRequest item = new CreateOrderRequest.OrderItemRequest();
        item.setSkuId(skuId);
        item.setSpuId(1L);
        item.setName("request-item");
        item.setPrice(price);
        item.setQuantity(quantity);
        return item;
    }

    private SkuBatchVO buildSku(Long skuId, Long spuId, String name, String image, String price) {
        SkuBatchVO sku = new SkuBatchVO();
        sku.setSkuId(skuId);
        sku.setSpuId(spuId);
        sku.setSpuStatus(1);
        sku.setSkuName(name);
        sku.setImage(image);
        sku.setPrice(new BigDecimal(price));
        return sku;
    }

    private FulfillmentSummaryVO buildFulfillmentSummary(Long orderId, String status, String statusText) {
        FulfillmentSummaryVO summary = new FulfillmentSummaryVO();
        summary.setOrderId(orderId);
        summary.setFulfillmentStatus(status);
        summary.setFulfillmentStatusText(statusText);
        return summary;
    }
}

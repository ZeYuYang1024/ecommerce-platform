package com.ecommerce.order.checkout;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.only;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ecommerce.common.checkout.CheckoutV2.Source;
import com.ecommerce.common.dto.CheckoutCartLine;
import com.ecommerce.common.dto.CouponVerifyVO;
import com.ecommerce.common.dto.OrderInventoryMessage;
import com.ecommerce.common.dto.SkuBatchVO;
import com.ecommerce.common.exception.GlobalExceptionHandler;
import com.ecommerce.common.outbox.OutboxService;
import com.ecommerce.common.result.BusinessException;
import com.ecommerce.common.result.Result;
import com.ecommerce.order.client.CartClient;
import com.ecommerce.order.client.CouponClient;
import com.ecommerce.order.client.LogisticsClient;
import com.ecommerce.order.client.MemberClient;
import com.ecommerce.order.client.ProductSpuClient;
import com.ecommerce.order.client.dto.CouponUseRequest;
import com.ecommerce.order.client.dto.CouponVerifyRequest;
import com.ecommerce.order.client.dto.MemberPointsReserveRequest;
import com.ecommerce.order.client.dto.MemberPointsReserveResponse;
import com.ecommerce.order.common.OrderErrorCode;
import com.ecommerce.order.dto.request.CreateOrderRequest;
import com.ecommerce.order.dto.response.OrderVO;
import com.ecommerce.order.entity.Order;
import com.ecommerce.order.entity.OrderItem;
import com.ecommerce.order.lifecycle.policy.OrderPaymentWindow;
import com.ecommerce.order.mapper.OrderItemMapper;
import com.ecommerce.order.mapper.OrderMapper;
import com.ecommerce.order.outbox.CouponReleaseOutboxService;
import com.ecommerce.order.query.OrderQueriesFixture;
import com.ecommerce.order.query.scope.OrderMerchantScope;
import com.ecommerce.order.query.view.OrderViews;

import feign.FeignException;
import feign.RetryableException;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionSynchronizationUtils;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.Map;

@ExtendWith(MockitoExtension.class)
class OrderCheckoutBehaviorTest {
    @Mock private OrderMapper orderMapper;
    @Mock private OrderItemMapper itemMapper;
    @Mock private ProductSpuClient productSpuClient;
    @Mock private CartClient cartClient;
    @Mock private CouponClient couponClient;
    @Mock private OutboxService outboxService;
    @Mock private CouponReleaseOutboxService couponReleaseOutboxService;
    @Mock private MemberClient memberClient;
    @Mock private LogisticsClient logisticsClient;

    private OrderCheckout checkout;
    private Order order;

    @BeforeEach
    void setUp() {
        lenient().doCallRealMethod().when(itemMapper).findByOrderIds(anyList());
        var views = new OrderViews(new OrderPaymentWindow(Duration.ofMinutes(30)));
        var queries =
                OrderQueriesFixture.create(
                        orderMapper,
                        itemMapper,
                        logisticsClient,
                        new OrderMerchantScope(itemMapper, productSpuClient),
                        views);
        checkout =
                OrderCheckoutFixture.create(
                        orderMapper,
                        itemMapper,
                        productSpuClient,
                        cartClient,
                        couponClient,
                        memberClient,
                        outboxService,
                        couponReleaseOutboxService,
                        queries,
                        views);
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

    @Test
    void shouldIncludePersistedCouponOnIdempotentReplay() {
        order.setClientRequestId("checkout-1");
        order.setUserCouponId(900L);
        when(orderMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(order);
        CreateOrderRequest request = buildRequest(List.of(buildRequestItem(1L, 1, "99.00")));
        request.setClientRequestId("checkout-1");
        request.setUserCouponId(900L);
        order.setCheckoutFingerprint(
                "736647d21d48520468e52aac0815a51146034c117b26c0ec7ebfb5dab8d3dbf9");
        when(itemMapper.selectList(any(LambdaQueryWrapper.class)))
                .thenReturn(Collections.emptyList());

        OrderVO replay = checkout.place(1L, request);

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

        assertThatThrownBy(() -> checkout.place(1L, request))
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

        CreateOrderRequest request =
                buildRequest(
                        List.of(
                                buildRequestItem(1L, 2, "1.00"),
                                buildRequestItem(2L, 1, "1.00"),
                                buildRequestItem(3L, 1, "1.00"),
                                buildRequestItem(4L, 1, "1.00")));
        request.setUserCouponId(900L);

        OrderVO result = checkout.place(1L, request);

        assertThat(result.getOriginalAmount()).isEqualByComparingTo("100.00");
        assertThat(result.getCouponDiscountAmount()).isEqualByComparingTo("20.00");
        assertThat(result.getTotalAmount()).isEqualByComparingTo("80.00");
        verify(couponClient)
                .verify(
                        argThat(
                                check ->
                                        check.getOrderAmount().equals(new BigDecimal("100.00"))
                                                && check.getMerchantSubtotals()
                                                        .equals(
                                                                Map.of(
                                                                        71L,
                                                                        new BigDecimal("65.00"),
                                                                        72L,
                                                                        new BigDecimal("20.00")))));
        verify(couponClient)
                .use(
                        argThat(
                                use ->
                                        Long.valueOf(900L).equals(use.getUserCouponId())
                                                && use.getOrderNo() != null));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("rejectedCouponResponses")
    void shouldReportCouponVerificationFailureBeforeWrites(
            String scenario, Result<CouponVerifyVO> response, int expectedCode, String expectedMessage) {
        CreateOrderRequest request = couponRequest(scenario, response);

        BusinessException error = assertThrows(BusinessException.class, () -> checkout.place(1L, request));
        Result<Void> result = new GlobalExceptionHandler().handleBusinessException(error);

        verifyRejectedCouponBeforeWrites();
        assertThat(result.getCode()).isEqualTo(expectedCode);
        assertThat(result.getMessage()).isEqualTo(expectedMessage);
    }

    private static List<Arguments> rejectedCouponResponses() {
        var invalid = new CouponVerifyVO();
        invalid.setValid(false);
        invalid.setDiscount(BigDecimal.ONE);
        var missingDiscount = new CouponVerifyVO();
        missingDiscount.setValid(true);
        String fallback = "coupon verification failed";
        return List.of(
                Arguments.of("missing-data", Result.ok(), 40010007, fallback),
                Arguments.of("invalid", Result.ok(invalid), 40010007, fallback),
                Arguments.of("missing-discount", Result.ok(missingDiscount), 40010007, fallback),
                Arguments.of("null-response", null, 40010007, fallback),
                Arguments.of("remote-error", Result.fail(503, "unavailable"), 503, "unavailable"),
                Arguments.of("null-message", Result.fail(503, null), 503, fallback),
                Arguments.of("empty-message", Result.fail(503, ""), 503, ""));
    }

    @ParameterizedTest
    @ValueSource(strings = {"-0.01", "50.01", "0.001", "1.005"})
    void shouldRejectInvalidCouponDiscountBeforeWrites(String discount) {
        CreateOrderRequest request = couponDiscountRequest(discount);

        assertThatThrownBy(() -> checkout.place(1L, request))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(OrderErrorCode.ORDER_FORBIDDEN);

        verifyRejectedCouponBeforeWrites();
    }

    private void verifyRejectedCouponBeforeWrites() {
        verifyCouponAgainstServerTotal();
        verify(orderMapper, never()).insert(any(Order.class));
        verify(itemMapper, never()).insert(any(OrderItem.class));
        verify(couponClient, never()).use(any());
        verify(memberClient, never()).reservePoints(any());
        verifyNoInteractions(outboxService);
    }

    @ParameterizedTest
    @CsvSource({"0.00, 50.00", "1.2300, 48.77", "50.00, 0.00"})
    void shouldConsumeCouponWithValidDiscount(String discount, String payable) {
        CreateOrderRequest request = couponDiscountRequest(discount);
        when(orderMapper.insert(any(Order.class))).thenReturn(1);
        when(itemMapper.insert(any(OrderItem.class))).thenReturn(1);
        when(couponClient.use(any())).thenReturn(Result.ok());

        OrderVO result = checkout.place(1L, request);

        verifyCouponAgainstServerTotal();
        assertThat(result.getOriginalAmount()).isEqualByComparingTo("50.00");
        assertThat(result.getCouponDiscountAmount()).isEqualByComparingTo(discount);
        assertThat(result.getTotalAmount()).isEqualByComparingTo(payable);
        verifyCouponUseForInsertedOrder();
    }

    @Test
    void shouldRejectPointsExceedingAfterCouponAmountByOneCentBeforeWrites() {
        CreateOrderRequest request = couponDiscountRequest("40.01");
        request.setUsePoints(true);
        request.setPointsToUse(1000);

        assertThatThrownBy(() -> checkout.place(1L, request))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(OrderErrorCode.ORDER_FORBIDDEN);

        verifyCouponAgainstServerTotal();
        verify(orderMapper, never()).insert(any(Order.class));
        verify(itemMapper, never()).insert(any(OrderItem.class));
        verify(couponClient, never()).use(any());
        verify(memberClient, never()).reservePoints(any());
        verifyNoInteractions(outboxService, couponReleaseOutboxService);
    }

    @Test
    void shouldAllowPointsExactlyCoveringAfterCouponAmount() {
        CreateOrderRequest request = pointsCheckout(reservationResponse(1000, "PR1"));

        OrderVO result = checkout.place(1L, request);

        verifyCouponAgainstServerTotal();
        assertThat(result.getTotalAmount()).isEqualByComparingTo("0.00");
        String orderNo = verifyCouponUseForInsertedOrder();
        var inserted = ArgumentCaptor.forClass(Order.class);
        verify(orderMapper).insert(inserted.capture());
        Order order = inserted.getValue();
        assertThat(order.getOriginalAmount()).isEqualByComparingTo("50.00");
        assertThat(order.getCouponDiscountAmount()).isEqualByComparingTo("40.00");
        assertThat(order.getPointsUsed()).isEqualTo(1000);
        assertThat(order.getPointsDeductionAmount()).isEqualByComparingTo("10.00");
        assertThat(order.getPointsDeductionRatio()).isEqualTo(100);
        assertThat(order.getTotalAmount()).isEqualByComparingTo("0.00");

        verifyPointsRequest(orderNo);
        var sequence = inOrder(orderMapper, couponClient);
        sequence.verify(orderMapper).setPointsReservation(order.getId(), "PR1");
        sequence.verify(couponClient).use(any());
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidReservations")
    void shouldRejectInvalidPointsReservation(
            String scenario, Result<MemberPointsReserveResponse> response) {
        CreateOrderRequest request = pointsCheckout(response);

        BusinessException error =
                assertThrows(BusinessException.class, () -> checkout.place(1L, request));
        Result<Void> result = new GlobalExceptionHandler().handleBusinessException(error);
        boolean remoteFailure = response != null && response.getCode() == 500;
        assertThat(result.getCode()).isEqualTo(remoteFailure ? 500 : 40010007);
        assertThat(result.getMessage())
                .isEqualTo(remoteFailure ? "insufficient points" : "points reservation failed");

        verifyCouponAgainstServerTotal();
        var inserted = ArgumentCaptor.forClass(Order.class);
        verify(orderMapper).insert(inserted.capture());
        verifyPointsRequest(inserted.getValue().getOrderNo());
        verify(orderMapper, never()).setPointsReservation(any(), any());
        verify(couponClient, never()).use(any());
        verify(memberClient, never()).releasePoints(any(), any());
    }

    private static List<Arguments> invalidReservations() {
        var failure = reservationResponse(1000, "PR1");
        failure.setCode(500);
        failure.setMessage("insufficient points");
        return List.of(
                Arguments.of("null response", null),
                Arguments.of("missing data", Result.<MemberPointsReserveResponse>ok()),
                Arguments.of("missing points", reservationResponse(null, "PR1")),
                Arguments.of("wrong points", reservationResponse(999, "PR1")),
                Arguments.of("null number", reservationResponse(1000, null)),
                Arguments.of("empty number", reservationResponse(1000, "")),
                Arguments.of("blank number", reservationResponse(1000, " \t")),
                invalidStatus("null status", null),
                invalidStatus("empty status", ""),
                invalidStatus("blank status", " \t"),
                invalidStatus("released", "RELEASED"),
                invalidStatus("consumed", "CONSUMED"),
                invalidStatus("confirmed", "CONFIRMED"),
                invalidStatus("unknown status", "UNKNOWN"),
                invalidStatus("lowercase status", "reserved"),
                invalidStatus("padded status", " RESERVED "),
                Arguments.of("failure with complete data", failure));
    }

    private static Arguments invalidStatus(String scenario, String status) {
        var response = reservationResponse(1000, "PR1");
        response.getData().setStatus(status);
        return Arguments.of(scenario, response);
    }

    private static Result<MemberPointsReserveResponse> reservationResponse(
            Integer points, String number) {
        var reservation = new MemberPointsReserveResponse();
        reservation.setReservationNo(number);
        reservation.setReservedPoints(points);
        reservation.setStatus("RESERVED");
        return Result.ok(reservation);
    }

    private CreateOrderRequest pointsCheckout(Result<MemberPointsReserveResponse> response) {
        CreateOrderRequest request = couponDiscountRequest("40.00");
        request.setUsePoints(true);
        request.setPointsToUse(1000);
        when(orderMapper.insert(any(Order.class))).thenReturn(1);
        when(itemMapper.insert(any(OrderItem.class))).thenReturn(1);
        when(memberClient.reservePoints(any())).thenReturn(response);
        // Let an incorrectly accepted reservation reach successful checkout.
        lenient().when(couponClient.use(any())).thenReturn(Result.ok());
        return request;
    }

    private void verifyPointsRequest(String orderNo) {
        assertThat(orderNo).isNotBlank();
        var reserved = ArgumentCaptor.forClass(MemberPointsReserveRequest.class);
        verify(memberClient).reservePoints(reserved.capture());
        assertThat(reserved.getValue().getOrderNo()).isEqualTo(orderNo);
        assertThat(reserved.getValue().getUserId()).isEqualTo(1L);
        assertThat(reserved.getValue().getPoints()).isEqualTo(1000);
    }

    private CreateOrderRequest couponDiscountRequest(String discount) {
        CouponVerifyVO verification = new CouponVerifyVO();
        verification.setValid(true);
        verification.setDiscount(new BigDecimal(discount));
        return couponRequest(discount, Result.ok(verification));
    }

    private CreateOrderRequest couponRequest(String scenario, Result<CouponVerifyVO> response) {
        SkuBatchVO sku = buildSku(1L, 1L, "Product", "img", "25.00");
        when(productSpuClient.batchQuerySkus(anyList())).thenReturn(Result.ok(List.of(sku)));
        when(couponClient.verify(any())).thenReturn(response);

        CreateOrderRequest request = buildRequest(List.of(buildRequestItem(1L, 2, "1.00")));
        request.setClientRequestId("coupon-limit-" + scenario);
        request.setUserCouponId(900L);
        return request;
    }

    private void verifyCouponAgainstServerTotal() {
        var check = ArgumentCaptor.forClass(CouponVerifyRequest.class);
        verify(couponClient).verify(check.capture());
        assertThat(check.getValue().getUserCouponId()).isEqualTo(900L);
        assertThat(check.getValue().getOrderAmount()).isEqualByComparingTo("50.00");
    }

    @Test
    void shouldReleaseCouponWhenCheckoutTransactionRollsBackAfterCouponUse() {
        CreateOrderRequest request = checkoutRequest(900L);
        when(couponClient.use(any())).thenReturn(Result.ok());

        completeCheckout(
                TransactionSynchronization.STATUS_ROLLED_BACK, () -> checkout.place(1L, request));

        String orderNo = verifyCouponUseForInsertedOrder();
        verify(couponReleaseOutboxService, only()).enqueue(900L, orderNo);
    }

    @Test
    void shouldReleaseSameCouponOnceWhenUseThrowsAndCheckoutRollsBack() {
        CreateOrderRequest request = checkoutRequest(900L);
        var failure = new IllegalStateException("coupon use timed out");
        when(couponClient.use(any())).thenThrow(failure);

        completeCheckout(
                TransactionSynchronization.STATUS_ROLLED_BACK,
                () -> assertThatThrownBy(() -> checkout.place(1L, request)).isSameAs(failure));

        String orderNo = verifyCouponUseForInsertedOrder();
        verify(couponReleaseOutboxService, only()).enqueue(900L, orderNo);
    }

    @Test
    void shouldKeepCouponWhenCheckoutCommits() {
        CreateOrderRequest request = checkoutRequest(900L);
        when(couponClient.use(any())).thenReturn(Result.ok());

        completeCheckout(
                TransactionSynchronization.STATUS_COMMITTED, () -> checkout.place(1L, request));

        verifyCouponUseForInsertedOrder();
        verifyNoInteractions(couponReleaseOutboxService);
    }

    @Test
    void shouldSkipCouponReleaseWhenCheckoutWithoutCouponRollsBack() {
        CreateOrderRequest request = checkoutRequest(null);

        completeCheckout(
                TransactionSynchronization.STATUS_ROLLED_BACK, () -> checkout.place(1L, request));

        verify(orderMapper).insert(any(Order.class));
        verifyNoInteractions(couponClient, couponReleaseOutboxService);
    }

    @Test
    void shouldSkipOrdinaryCouponReleaseWhenLegacyCheckoutRollsBack() {
        CreateOrderRequest request = checkoutRequest(900L);
        when(couponClient.use(any())).thenReturn(Result.ok());
        Source source =
                LegacyScope.source(
                        Map.of(
                                "order_no", "legacy-order",
                                "user_id", 1L,
                                "origin", "LEGACY",
                                "phase", "LEGACY_READY",
                                "generation", "test-generation",
                                "user_coupon_id", 900L,
                                "points", 0));
        // Mirror LegacyScope.run without its database transactions.
        @SuppressWarnings("unchecked")
        var active = (ThreadLocal<Source>) ReflectionTestUtils.getField(LegacyScope.class, "ACTIVE");
        assertThat(LegacyScope.current()).isNull();

        completeCheckout(
                TransactionSynchronization.STATUS_ROLLED_BACK,
                () -> {
                    active.set(source);
                    try {
                        checkout.place(1L, request);
                    } finally {
                        active.remove();
                    }
                });

        assertThat(verifyCouponUseForInsertedOrder()).isEqualTo("legacy-order");
        verifyNoInteractions(couponReleaseOutboxService);
    }

    private CreateOrderRequest checkoutRequest(Long couponId) {
        when(orderMapper.insert(any(Order.class))).thenReturn(1);
        when(itemMapper.insert(any(OrderItem.class))).thenReturn(1);
        when(productSpuClient.batchQuerySkus(anyList()))
                .thenReturn(Result.ok(List.of(buildSku(1L, 1L, "Product", "img-1", "99.00"))));
        if (couponId != null) {
            CouponVerifyVO verification = new CouponVerifyVO();
            verification.setValid(true);
            verification.setDiscount(BigDecimal.ZERO);
            when(couponClient.verify(any())).thenReturn(Result.ok(verification));
        }
        CreateOrderRequest request = buildRequest(List.of(buildRequestItem(1L, 1, "99.00")));
        request.setUserCouponId(couponId);
        return request;
    }

    private String verifyCouponUseForInsertedOrder() {
        var inserted = ArgumentCaptor.forClass(Order.class);
        verify(orderMapper).insert(inserted.capture());
        var used = ArgumentCaptor.forClass(CouponUseRequest.class);
        verify(couponClient).use(used.capture());
        assertThat(used.getValue().getUserCouponId()).isEqualTo(900L);
        String orderNo = used.getValue().getOrderNo();
        assertThat(orderNo).isNotBlank().isEqualTo(inserted.getValue().getOrderNo());
        return orderNo;
    }

    private void completeCheckout(int status, Runnable action) {
        TransactionSynchronizationManager.initSynchronization();
        try {
            action.run();
            verifyNoInteractions(couponReleaseOutboxService);
            TransactionSynchronizationUtils.triggerAfterCompletion(status);
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void shouldCreateOrder() {
        when(orderMapper.insert(any(Order.class))).thenReturn(1);
        when(itemMapper.insert(any(OrderItem.class))).thenReturn(1);
        when(productSpuClient.batchQuerySkus(anyList()))
                .thenReturn(Result.ok(List.of(buildSku(1L, 1L, "Product", "img-1", "99.00"))));

        CreateOrderRequest req = buildRequest(List.of(buildRequestItem(1L, 2, "99.00")));

        OrderVO vo = checkout.place(1L, req);

        assertThat(vo.getOrderNo()).isNotBlank();
        assertThat(vo.getStatus()).isEqualTo(0);
        assertThat(vo.getTotalAmount()).isEqualByComparingTo("198.00");
        verify(outboxService)
                .enqueue(
                        eq("order"),
                        anyString(),
                        eq("order-created"),
                        any(OrderInventoryMessage.class));
    }

    @Test
    void shouldRejectEmptyItems() {
        CreateOrderRequest req = new CreateOrderRequest();
        req.setItems(Collections.emptyList());

        assertThatThrownBy(() -> checkout.place(1L, req))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode().getCode())
                .isEqualTo(OrderErrorCode.ORDER_ITEMS_EMPTY.getCode());
    }

    @ParameterizedTest
    @CsvSource({"0.001, 1", "1.005, 2"})
    void shouldRejectFractionalCentSkuPriceBeforeDiscountsAndWrites(String price, int quantity) {
        when(productSpuClient.batchQuerySkus(anyList()))
                .thenReturn(Result.ok(List.of(buildSku(1L, 99L, "SKU", "sku.png", price))));
        CreateOrderRequest request = buildRequest(List.of(buildRequestItem(1L, quantity, "1.00")));
        request.setUserCouponId(900L);
        request.setUsePoints(true);
        request.setPointsToUse(1);

        BusinessException error =
                assertThrows(BusinessException.class, () -> checkout.place(1L, request));

        assertThat(error.getErrorCode().getCode())
                .isEqualTo(OrderErrorCode.ORDER_ITEM_UNAVAILABLE.getCode());
        verifyNoInteractions(couponClient, memberClient, outboxService, couponReleaseOutboxService);
        verify(orderMapper, never()).insert(any(Order.class));
        verify(itemMapper, never()).insert(any(OrderItem.class));
    }

    @ParameterizedTest
    @CsvSource({"1.2300, 2.46", "0.00, 0.00"})
    void shouldPreserveWholeCentSkuPrice(String price, String total) {
        when(productSpuClient.batchQuerySkus(anyList()))
                .thenReturn(Result.ok(List.of(buildSku(1L, 99L, "SKU", "sku.png", price))));
        when(orderMapper.insert(any(Order.class))).thenReturn(1);
        when(itemMapper.insert(any(OrderItem.class))).thenReturn(1);
        CreateOrderRequest request = buildRequest(List.of(buildRequestItem(1L, 2, "1.00")));

        OrderVO result = checkout.place(1L, request);

        ArgumentCaptor<OrderItem> item = ArgumentCaptor.forClass(OrderItem.class);
        verify(itemMapper).insert(item.capture());
        assertThat(item.getValue().getPrice()).isEqualTo(new BigDecimal(price));
        assertThat(item.getValue().getTotalPrice()).isEqualByComparingTo(total);
        ArgumentCaptor<Order> saved = ArgumentCaptor.forClass(Order.class);
        verify(orderMapper).insert(saved.capture());
        assertThat(saved.getValue().getOriginalAmount()).isEqualByComparingTo(total);
        assertThat(saved.getValue().getTotalAmount()).isEqualByComparingTo(total);
        assertThat(result.getTotalAmount()).isEqualByComparingTo(total);
    }

    @Test
    void shouldUseTrustedSkuSnapshotWhenCreatingOrder() {
        when(orderMapper.insert(any(Order.class))).thenReturn(1);
        when(itemMapper.insert(any(OrderItem.class))).thenReturn(1);
        when(productSpuClient.batchQuerySkus(anyList()))
                .thenReturn(
                        Result.ok(
                                List.of(
                                        buildSku(
                                                1L, 99L, "Trusted SKU", "trusted.png", "129.00"))));

        CreateOrderRequest req = buildRequest(List.of(buildRequestItem(1L, 2, "0.01")));
        req.getItems().getFirst().setSpuId(1L);
        req.getItems().getFirst().setName("Fake");
        req.getItems().getFirst().setImage("fake.png");

        OrderVO vo = checkout.place(1L, req);

        assertThat(vo.getTotalAmount()).isEqualByComparingTo("258.00");
        verify(itemMapper)
                .insert(
                        argThat(
                                (OrderItem saved) ->
                                        Long.valueOf(1L).equals(saved.getSkuId())
                                                && Long.valueOf(99L).equals(saved.getSpuId())
                                                && "Trusted SKU".equals(saved.getName())
                                                && "trusted.png".equals(saved.getImage())
                                                && saved.getPrice()
                                                                .compareTo(new BigDecimal("129.00"))
                                                        == 0));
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
        CreateOrderRequest request =
                buildRequest(
                        List.of(
                                buildRequestItem(1L, 1, "0.01"),
                                buildRequestItem(2L, 1, "0.01"),
                                buildRequestItem(3L, 1, "0.01")));
        request.setClientRequestId("variant-checkout");

        checkout.place(1L, request);

        ArgumentCaptor<Order> savedOrder = ArgumentCaptor.forClass(Order.class);
        verify(orderMapper).insert(savedOrder.capture());
        ArgumentCaptor<OrderItem> savedItems = ArgumentCaptor.forClass(OrderItem.class);
        verify(itemMapper, times(3)).insert(savedItems.capture());
        List<String> expectedNames =
                List.of("衬衫 · 标准款 · 颜色：红色 · 尺码：0 · 有帽：false", "衬衫 · 标准款 · 颜色：蓝色", "衬衫 · 颜色：绿色");
        assertThat(savedItems.getAllValues())
                .extracting(OrderItem::getName)
                .containsExactlyElementsOf(expectedNames);

        when(orderMapper.selectOne(any(LambdaQueryWrapper.class)))
                .thenReturn(savedOrder.getValue());
        when(itemMapper.selectList(any(LambdaQueryWrapper.class)))
                .thenReturn(savedItems.getAllValues());
        red.setSpec("{\"颜色\":\"紫色\"}");

        OrderVO replay = checkout.place(1L, request);

        assertThat(replay.getItems())
                .extracting(OrderVO.OrderItemVO::getName)
                .containsExactlyElementsOf(expectedNames);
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

        checkout.place(
                1L,
                buildRequest(
                        List.of(
                                buildRequestItem(1L, 1, "0.01"),
                                buildRequestItem(2L, 1, "0.01"),
                                buildRequestItem(3L, 1, "0.01"))));

        ArgumentCaptor<OrderItem> savedItems = ArgumentCaptor.forClass(OrderItem.class);
        verify(itemMapper, times(3)).insert(savedItems.capture());
        assertThat(savedItems.getAllValues())
                .extracting(OrderItem::getName)
                .containsExactly("标准款", "衬衫 · 规格 2", "规格 3");
    }

    @Test
    void shouldBoundLongVariantNamesAndKeepSamePrefixSkusDistinct() {
        String commonPrefix = "🧵".repeat(260);
        SkuBatchVO red = buildSku(1L, 99L, "标准款", "red.png", "129.00");
        red.setSpec("{\"款式\":\"" + commonPrefix + "红色\"}");
        SkuBatchVO blue = buildSku(2L, 99L, "标准款", "blue.png", "129.00");
        blue.setSpec("{\"款式\":\"" + commonPrefix + "蓝色\"}");
        when(productSpuClient.batchQuerySkus(List.of(1L, 2L)))
                .thenReturn(Result.ok(List.of(red, blue)));

        checkout.place(
                1L,
                buildRequest(
                        List.of(buildRequestItem(1L, 1, "0.01"), buildRequestItem(2L, 1, "0.01"))));

        ArgumentCaptor<OrderItem> savedItems = ArgumentCaptor.forClass(OrderItem.class);
        verify(itemMapper, times(2)).insert(savedItems.capture());
        assertThat(savedItems.getAllValues())
                .allSatisfy(
                        item -> {
                            String name = item.getName();
                            assertThat(name)
                                    .startsWith("标准款 · 款式：🧵")
                                    .endsWith("…（SKU " + item.getSkuId() + "）");
                            assertThat(name.codePointCount(0, name.length())).isEqualTo(256);
                            assertThat(
                                            name.codePoints()
                                                    .anyMatch(
                                                            value ->
                                                                    value >= Character.MIN_SURROGATE
                                                                            && value
                                                                                    <= Character
                                                                                            .MAX_SURROGATE))
                                    .isFalse();
                        });
    }

    @Test
    void shouldFailOrderCreationWhenOutboxEnqueueFails() {
        when(orderMapper.insert(any(Order.class))).thenReturn(1);
        when(itemMapper.insert(any(OrderItem.class))).thenReturn(1);
        when(productSpuClient.batchQuerySkus(anyList()))
                .thenReturn(Result.ok(List.of(buildSku(1L, 1L, "Product", "img-1", "99.00"))));
        doThrow(new RuntimeException("persist outbox failed"))
                .when(outboxService)
                .enqueue(
                        eq("order"),
                        anyString(),
                        eq("order-created"),
                        any(OrderInventoryMessage.class));

        CreateOrderRequest req = buildRequest(List.of(buildRequestItem(1L, 1, "99.00")));

        assertThatThrownBy(() -> checkout.place(1L, req))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("persist outbox failed");
    }

    @Test
    void shouldEnqueueSingleInventoryMessageForWholeOrder() {
        when(orderMapper.insert(any(Order.class))).thenReturn(1);
        when(itemMapper.insert(any(OrderItem.class))).thenReturn(1);
        when(productSpuClient.batchQuerySkus(anyList()))
                .thenReturn(
                        Result.ok(
                                List.of(
                                        buildSku(1L, 11L, "A", "a.png", "10.00"),
                                        buildSku(2L, 22L, "B", "b.png", "20.00"))));

        CreateOrderRequest req =
                buildRequest(
                        List.of(buildRequestItem(1L, 2, "0.01"), buildRequestItem(2L, 1, "0.01")));

        checkout.place(1L, req);

        verify(outboxService, times(1))
                .enqueue(
                        eq("order"),
                        anyString(),
                        eq("order-created"),
                        argThat(
                                (OrderInventoryMessage message) ->
                                        message != null
                                                && message.getItems() != null
                                                && message.getItems().size() == 2
                                                && message.getItems().stream()
                                                        .anyMatch(
                                                                i ->
                                                                        Long.valueOf(1L)
                                                                                        .equals(
                                                                                                i
                                                                                                        .getSkuId())
                                                                                && Integer.valueOf(
                                                                                                2)
                                                                                        .equals(
                                                                                                i
                                                                                                        .getQuantity()))
                                                && message.getItems().stream()
                                                        .anyMatch(
                                                                i ->
                                                                        Long.valueOf(2L)
                                                                                        .equals(
                                                                                                i
                                                                                                        .getSkuId())
                                                                                && Integer.valueOf(
                                                                                                1)
                                                                                        .equals(
                                                                                                i
                                                                                                        .getQuantity()))));
    }

    @Test
    void shouldAttachTransactionMetadataToInventoryMessage() {
        when(orderMapper.insert(any(Order.class))).thenReturn(1);
        when(itemMapper.insert(any(OrderItem.class))).thenReturn(1);
        when(productSpuClient.batchQuerySkus(anyList()))
                .thenReturn(Result.ok(List.of(buildSku(1L, 11L, "A", "a.png", "10.00"))));

        CreateOrderRequest req = buildRequest(List.of(buildRequestItem(1L, 2, "0.01")));

        checkout.place(1L, req);

        verify(outboxService)
                .enqueue(
                        eq("order"),
                        anyString(),
                        eq("order-created"),
                        argThat(
                                (OrderInventoryMessage message) ->
                                        message != null
                                                && message.getTransactionId() != null
                                                && !message.getTransactionId().isBlank()
                                                && ("order-created:" + message.getOrderNo())
                                                        .equals(message.getIdempotencyKey())));
    }

    @Test
    void shouldEnqueueOrderCreatedWithThePersistedOrderNumber() {
        when(orderMapper.insert(any(Order.class))).thenReturn(1);
        when(itemMapper.insert(any(OrderItem.class))).thenReturn(1);
        when(productSpuClient.batchQuerySkus(anyList()))
                .thenReturn(Result.ok(List.of(buildSku(1L, 1L, "Product", "img-1", "99.00"))));

        CreateOrderRequest req = buildRequest(List.of(buildRequestItem(1L, 1, "99.00")));

        var result = checkout.place(1L, req);

        verify(outboxService)
                .enqueue(
                        eq("order"),
                        eq(result.getOrderNo()),
                        eq("order-created"),
                        argThat((OrderInventoryMessage message) -> result.getOrderNo().equals(message.getOrderNo())));
    }

    @ParameterizedTest
    @ValueSource(classes = {FeignException.InternalServerError.class, RetryableException.class})
    void cartFailureAllowsRetryOfOnlyThePurchasedQuantity(
            Class<? extends FeignException> failureType) {
        when(orderMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(order);
        when(orderMapper.selectById(1L)).thenReturn(order);
        OrderItem item = new OrderItem();
        item.setOrderId(1L);
        item.setSkuId(42L);
        item.setQuantity(1);
        when(itemMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(item));

        var requested =
                List.of(
                        new CheckoutCartLine(42L, 2, "first", 0L),
                        new CheckoutCartLine(43L, 1, "second", 0L));
        var purchased = List.of(new CheckoutCartLine(42L, 1, "first", 0L));
        when(cartClient.removePurchased(1L, 1L, purchased))
                .thenThrow(failureType)
                .thenReturn(Result.ok());

        Result<Void> failure = checkout.cleanPurchasedCart(1L, order.getOrderNo(), requested);
        assertThat(failure.getCode()).isEqualTo(503);
        assertThat(failure.getMessage()).contains("请重试");
        assertThat(checkout.cleanPurchasedCart(1L, order.getOrderNo(), requested).getCode())
                .isEqualTo(200);
        verify(cartClient, times(2)).removePurchased(1L, 1L, purchased);
    }

    @Test
    void shouldCreateOrderWithMultipleItems() {
        when(orderMapper.insert(any(Order.class))).thenReturn(1);
        when(itemMapper.insert(any(OrderItem.class))).thenReturn(1);
        when(productSpuClient.batchQuerySkus(anyList()))
                .thenReturn(
                        Result.ok(
                                List.of(
                                        buildSku(1L, 1L, "A", "a.png", "10.00"),
                                        buildSku(2L, 1L, "B", "b.png", "20.00"),
                                        buildSku(3L, 2L, "C", "c.png", "0.01"))));

        CreateOrderRequest req =
                buildRequest(
                        List.of(
                                buildRequestItem(1L, 1, "10.00"),
                                buildRequestItem(2L, 3, "20.00"),
                                buildRequestItem(3L, 100, "0.01")));

        OrderVO vo = checkout.place(1L, req);

        assertThat(vo.getTotalAmount()).isEqualByComparingTo("71.00");
    }

    @Test
    void shouldCreateOrderWithSingleLargeQuantity() {
        when(orderMapper.insert(any(Order.class))).thenReturn(1);
        when(itemMapper.insert(any(OrderItem.class))).thenReturn(1);
        when(productSpuClient.batchQuerySkus(anyList()))
                .thenReturn(Result.ok(List.of(buildSku(1L, 1L, "Bulk", "bulk.png", "1.00"))));

        CreateOrderRequest req = buildRequest(List.of(buildRequestItem(1L, 9999, "1.00")));

        assertThat(checkout.place(1L, req).getTotalAmount()).isEqualByComparingTo("9999.00");
    }

    private CreateOrderRequest buildRequest(List<CreateOrderRequest.OrderItemRequest> items) {
        CreateOrderRequest req = new CreateOrderRequest();
        req.setReceiverName("receiver");
        req.setReceiverPhone("13800001111");
        req.setReceiverAddress("address");
        req.setItems(items);
        return req;
    }

    private CreateOrderRequest.OrderItemRequest buildRequestItem(
            Long skuId, int quantity, String price) {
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
}

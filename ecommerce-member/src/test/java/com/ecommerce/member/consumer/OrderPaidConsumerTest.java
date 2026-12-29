package com.ecommerce.member.consumer;

import com.ecommerce.common.constant.OrderStatus;
import com.ecommerce.common.dto.OrderMemberVO;
import com.ecommerce.common.dto.OrderPaidMessage;
import com.ecommerce.common.result.Result;
import com.ecommerce.member.checkout.CheckoutDriver;
import com.ecommerce.member.client.OrderClient;
import com.ecommerce.member.service.MemberOrderPaymentService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;

class OrderPaidConsumerTest {
    private static final String ORDER_NO = "member-paid-42";

    private final OrderClient orders = mock(OrderClient.class);
    private final MemberOrderPaymentService payments = mock(MemberOrderPaymentService.class);
    private final OrderPaidConsumer consumer = new OrderPaidConsumer(orders, payments);
    private final OrderPaidMessage message = new OrderPaidMessage(ORDER_NO, OrderStatus.PAID, null);

    private CheckoutDriver installDriver() {
        CheckoutDriver driver = mock(CheckoutDriver.class);
        ReflectionTestUtils.setField(consumer, "checkout", driver);
        return driver;
    }

    private OrderMemberVO stubPaidOrder() {
        OrderMemberVO order = new OrderMemberVO();
        order.setOrderNo(ORDER_NO);
        order.setStatus(OrderStatus.PAID);
        when(orders.getOrderForMember(ORDER_NO)).thenReturn(Result.ok(order));
        return order;
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(ints = {OrderStatus.PAID, OrderStatus.CANCELLED})
    void driverTakesOverBeforeStatusFiltering(Integer status) {
        message.setStatus(status);
        CheckoutDriver driver = installDriver();
        when(driver.route(eq(ORDER_NO), same(message))).thenReturn(true);
        // A missing return would let the legacy path reach confirmPayment.
        stubPaidOrder();

        consumer.onMessage(message);

        verify(driver).route(eq(ORDER_NO), same(message));
        verifyNoInteractions(orders, payments);
    }

    @Test
    void routeFailurePropagatesWithoutFallback() {
        CheckoutDriver driver = installDriver();
        RuntimeException failure = new RuntimeException("wakeup write failed");
        when(driver.route(eq(ORDER_NO), same(message))).thenThrow(failure);

        assertSame(failure, assertThrows(RuntimeException.class, () -> consumer.onMessage(message)));
        verifyNoInteractions(orders, payments);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void paidOrderIsConfirmedOnceWhenUnhandled(boolean driverPresent) {
        // false is a reserved route outcome in the listener.
        CheckoutDriver driver = driverPresent ? installDriver() : null;
        if (driverPresent) when(driver.route(eq(ORDER_NO), same(message))).thenReturn(false);
        OrderMemberVO order = stubPaidOrder();

        consumer.onMessage(message);

        if (driverPresent) verify(driver).route(eq(ORDER_NO), same(message));
        verify(orders).getOrderForMember(ORDER_NO);
        verify(payments).confirmPayment(same(order));
        verifyNoMoreInteractions(orders, payments);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(ints = OrderStatus.PENDING)
    void ignoresUnpaidWithoutDriver(Integer status) {
        message.setStatus(status);
        consumer.onMessage(message);
        verifyNoInteractions(orders, payments);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(ints = OrderStatus.PENDING)
    void ignoresUnpaidAfterDriverDeclines(Integer status) {
        message.setStatus(status);
        CheckoutDriver driver = installDriver();
        when(driver.route(eq(ORDER_NO), same(message))).thenReturn(false);

        consumer.onMessage(message);

        verify(driver).route(eq(ORDER_NO), same(message));
        verifyNoInteractions(orders, payments);
    }

    static Stream<Result<OrderMemberVO>> invalidResponses() {
        OrderMemberVO order = new OrderMemberVO();
        order.setOrderNo(ORDER_NO);
        order.setStatus(OrderStatus.PAID);
        Result<OrderMemberVO> errorWithData = Result.ok(order);
        errorWithData.setCode(503);
        return Stream.of(null, errorWithData, Result.ok());
    }

    @ParameterizedTest
    @MethodSource("invalidResponses")
    void rejectsInvalidLookupWithoutConfirming(Result<OrderMemberVO> response) {
        when(orders.getOrderForMember(ORDER_NO)).thenReturn(response);

        assertThrows(IllegalStateException.class, () -> consumer.onMessage(message));

        verify(orders).getOrderForMember(ORDER_NO);
        verifyNoInteractions(payments);
    }

    @Test
    void confirmationFailurePropagates() {
        OrderMemberVO order = stubPaidOrder();
        RuntimeException failure = new RuntimeException("confirmation failed");
        doThrow(failure).when(payments).confirmPayment(same(order));

        assertSame(failure, assertThrows(RuntimeException.class, () -> consumer.onMessage(message)));
        verify(payments).confirmPayment(same(order));
    }
}

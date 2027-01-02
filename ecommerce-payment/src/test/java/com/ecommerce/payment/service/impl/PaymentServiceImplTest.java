package com.ecommerce.payment.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ecommerce.common.checkout.CheckoutV2;
import com.ecommerce.common.config.JacksonConfig;
import com.ecommerce.common.dto.CompensationRefundRequest;
import com.ecommerce.common.dto.OrderInternalVO;
import com.ecommerce.common.dto.OrderPaidMessage;
import com.ecommerce.common.dto.AfterSaleRefundRequest;
import com.ecommerce.common.dto.ManualRefundCommand;
import com.ecommerce.common.dto.OrderRefundedMessage;
import com.ecommerce.common.outbox.OutboxMessage;
import com.ecommerce.common.outbox.OutboxQuery;
import com.ecommerce.common.outbox.OutboxSummary;
import com.ecommerce.common.outbox.OutboxService;
import com.ecommerce.common.result.BusinessException;
import com.ecommerce.common.result.Result;
import com.ecommerce.payment.client.OrderClient;
import com.ecommerce.payment.client.OrderClientFallback;
import com.ecommerce.payment.common.PaymentErrorCode;
import com.ecommerce.payment.dto.request.PayRequest;
import com.ecommerce.payment.dto.request.RefundRequest;
import com.ecommerce.payment.dto.response.ManualRefundResult;
import com.ecommerce.payment.dto.response.OutboxMessageVO;
import com.ecommerce.payment.dto.response.PaymentVO;
import com.ecommerce.payment.entity.Payment;
import com.ecommerce.payment.entity.Refund;
import com.ecommerce.payment.mapper.PaymentMapper;
import com.ecommerce.payment.mapper.RefundMapper;
import com.ecommerce.payment.service.RefundLedger;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PaymentServiceImplTest {

    @Mock
    private PaymentMapper paymentMapper;

    @Mock
    private RefundMapper refundMapper;

    @Mock
    private OrderClient orderClient;

    @Mock
    private OutboxService outboxService;

    @Mock
    private RocketMQTemplate rocketMQTemplate;

    @InjectMocks
    private PaymentServiceImpl service;

    private Payment payment;

    @BeforeEach
    void setUp() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), Payment.class);

        payment = new Payment();
        payment.setId(1L);
        payment.setPaymentNo("PAY202605091200000001");
        payment.setOrderNo("202605091200000001");
        payment.setOrderId(1L);
        payment.setUserId(1L);
        payment.setAmount(new BigDecimal("6999.00"));
        payment.setStatus(1);
        payment.setPayMethod("wx_jsapi");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void manualRefundRequestV1(boolean afterShipment) throws Exception {
        var method = OrderClient.class.getMethod("requestManualRefund", String.class, ManualRefundCommand.class);
        assertThat(method.getAnnotation(PostMapping.class).value())
                .containsExactly("/api/v1/internal/orders/{orderNo}/manual-refunds");
        var path = method.getParameters()[0];
        var variable = path.getAnnotation(PathVariable.class);
        assertThat(variable.value().isEmpty() ? path.getName() : variable.value()).isEqualTo("orderNo");
        assertThat(method.getParameters()[1].isAnnotationPresent(RequestBody.class)).isTrue();

        when(paymentMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(payment);
        when(orderClient.requestManualRefund(eq(payment.getOrderNo()), any())).thenReturn(Result.ok());
        var request = new RefundRequest();
        request.setClientRequestId(afterShipment ? "partial-2" : "full-1");
        request.setReason(afterShipment ? "  damaged item  " : "  cancel order  ");
        request.setAmount(afterShipment ? new BigDecimal("12.34") : null);
        if (afterShipment) {
            service.refundAfterShipment(payment.getOrderNo(), request);
        } else {
            service.refund(payment.getOrderNo(), request);
        }

        var command = ArgumentCaptor.forClass(ManualRefundCommand.class);
        verify(orderClient).requestManualRefund(eq(payment.getOrderNo()), command.capture());
        var sample = Path.of("../ecommerce-order/src/test/resources/contracts/manual-refund-request-v1.json");
        try (var context = new AnnotationConfigApplicationContext(JacksonConfig.class)) {
            var mapper = context.getBean(JsonMapper.class);
            var body = mapper.readTree(mapper.writeValueAsBytes(command.getValue()));
            assertThat(body.path("afterShipment").isBoolean()).isTrue();
            assertThat(afterShipment ? body.path("amount").isNumber() : body.path("amount").isNull()).isTrue();
            assertThat(body).isEqualTo(mapper.readTree(Files.readAllBytes(sample)).path(afterShipment ? "after" : "before"));
        }
    }

    @Nested
    class ManualRefundSubmissionFailureTests {
        // Keep stubbed retries visible to verifyNoMoreInteractions under Mockito strict stubbing.
        @ParameterizedTest
        @ValueSource(booleans = {false, true})
        void nullReplyReportsUnavailable(boolean afterShipment) {
            lenient().when(orderClient.requestManualRefund(anyString(), any())).thenReturn(null);
            assertSubmissionFailure(afterShipment, "null-reply", 50010007, "订单服务暂不可用，请重试");
        }

        @ParameterizedTest
        @ValueSource(booleans = {false, true})
        void preservesFallbackError(boolean afterShipment) {
            var fallback = new OrderClientFallback().create(new IllegalStateException());
            lenient().when(orderClient.requestManualRefund(anyString(), any())).thenAnswer(invocation ->
                    fallback.requestManualRefund(invocation.getArgument(0), invocation.getArgument(1)));
            assertSubmissionFailure(afterShipment, "fallback", 503, "订单服务暂不可用，请重试");
        }

        @ParameterizedTest
        @ValueSource(booleans = {false, true})
        void preservesOrderRejection(boolean afterShipment) {
            lenient().when(orderClient.requestManualRefund(anyString(), any())).thenReturn(Result.fail(409, "订单状态不允许退款"));
            assertSubmissionFailure(afterShipment, "rejected", 409, "订单状态不允许退款");
        }

        private void assertSubmissionFailure(boolean afterShipment, String scenario, int code, String message) {
            when(paymentMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(payment);
            String orderNo = payment.getOrderNo();
            String requestId = scenario + (afterShipment ? "-after" : "-before");
            BigDecimal amount = afterShipment ? new BigDecimal("12.34") : null;
            var expected = new ManualRefundCommand(requestId, "damaged item", amount, afterShipment);
            var request = new RefundRequest();
            request.setClientRequestId(requestId);
            request.setReason("  damaged item  ");
            request.setAmount(amount);

            var error = assertThrows(BusinessException.class, () -> {
                if (afterShipment) {
                    service.refundAfterShipment(orderNo, request);
                } else {
                    service.refund(orderNo, request);
                }
            });
            assertThat(error.getErrorCode().getCode()).isEqualTo(code);
            assertThat(error.getMessage()).isEqualTo(message);
            verify(orderClient).requestManualRefund(orderNo, expected);
            verifyNoMoreInteractions(orderClient);
            verify(paymentMapper).selectOne(any(LambdaQueryWrapper.class));
            verifyNoMoreInteractions(paymentMapper);
            verifyNoInteractions(refundMapper, outboxService);
        }
    }

    @Nested
    class ManualRefundResultTests {
        private final OutboxQuery query = new OutboxQuery("manual-refund", "order-refunded", null, "ORDER-1:original-id");
        private final Page<OutboxMessage> page = new Page<>(1, 1);
        private final ManualRefundResult unknown = new ManualRefundResult("UNKNOWN", null, null);

        @BeforeEach
        void stubLocalQuery() {
            when(outboxService.queryMessages(query, 1, 1)).thenReturn(page);
        }

        @ParameterizedTest
        @ValueSource(strings = {"REJECTED", "PENDING", "UNKNOWN"})
        void manualRefundStateV1(String state) throws Exception {
            var method = OrderClient.class.getMethod("manualRefundState", String.class, String.class);
            assertThat(method.getAnnotation(GetMapping.class).value())
                    .containsExactly("/api/v1/internal/orders/{orderNo}/manual-refunds/{requestId}");
            assertThat(method.getParameters()).extracting(parameter -> {
                var variable = AnnotatedElementUtils.findMergedAnnotation(parameter, PathVariable.class);
                assertThat(variable).isNotNull();
                return variable.value().isEmpty() ? parameter.getName() : variable.value();
            }).containsExactly("orderNo", "requestId");

            var sample = Path.of("../ecommerce-order/src/test/resources/contracts/manual-refund-state-v1.json");
            try (var context = new AnnotationConfigApplicationContext(JacksonConfig.class)) {
                var mapper = context.getBean(JsonMapper.class);
                var type = mapper.getTypeFactory().constructType(method.getGenericReturnType());
                assertThat(type.getRawClass()).isEqualTo(Result.class);
                assertThat(type.containedType(0).getRawClass()).isEqualTo(String.class);
                var body = mapper.readTree(Files.readAllBytes(sample)).required(state);
                Result<String> response = mapper.treeToValue(body, type);
                assertThat(response.getCode()).isEqualTo(200);
                assertThat(response.getMessage()).isEqualTo("success");
                assertThat(response.getData()).isEqualTo(state);

                String reason = "REJECTED".equals(state) ? "当前订单状态或剩余可退金额不支持此次退款" : null;
                assertFallback(response, new ManualRefundResult(state, null, reason));
            }
        }

        @Test
        void returnsLocalSuccessWithoutOrderLookup() {
            assertLocal("""
                    {"refundStatus":"SUCCESS","refundNo":"REF-1"}
                    """, new ManualRefundResult("SUCCESS", "REF-1", null));
        }

        @Test
        void returnsLocalFailureWithoutOrderLookup() {
            assertLocal("""
                    {"refundStatus":"FAILED","refundNo":null,"failureReason":"支付状态不支持此次退款"}
                    """, new ManualRefundResult("FAILED", null, "支付状态不支持此次退款"));
        }

        @Test
        void returnsOrderRejectionWithReason() {
            assertFallback(Result.ok("REJECTED"),
                    new ManualRefundResult("REJECTED", null, "当前订单状态或剩余可退金额不支持此次退款"));
        }

        @Test
        void returnsPendingOrderState() {
            assertFallback(Result.ok("PENDING"), new ManualRefundResult("PENDING", null, null));
        }

        @Test
        void returnsUnknownForUnknownOrderState() {
            assertFallback(Result.ok("UNKNOWN"), unknown);
        }

        @Test
        void returnsUnknownForUnrecognizedOrderState() {
            assertFallback(Result.ok("UNRECOGNIZED"), unknown);
        }

        @Test
        void returnsUnknownForNullOrderData() {
            assertFallback(Result.ok(), unknown);
        }

        @Test
        void returnsUnknownForNullOrderResponse() {
            assertFallback(null, unknown);
        }

        @Test
        void ignoresRejectionOnNon200Response() {
            var response = Result.ok("REJECTED");
            response.setCode(500);
            assertFallback(response, unknown);
        }

        private void assertLocal(String payload, ManualRefundResult expected) {
            var outcome = new OutboxMessage();
            outcome.setPayloadJson(payload);
            page.setRecords(List.of(outcome));

            assertResult(expected);
            verifyNoMoreInteractions(outboxService, orderClient);
        }

        private void assertFallback(Result<String> response, ManualRefundResult expected) {
            when(orderClient.manualRefundState("ORDER-1", "original-id")).thenReturn(response);

            assertResult(expected);
            verify(orderClient).manualRefundState("ORDER-1", "original-id");
            verifyNoMoreInteractions(outboxService, orderClient);
        }

        private void assertResult(ManualRefundResult expected) {
            assertThat(service.manualRefundResult("ORDER-1", "original-id")).isEqualTo(expected);
            verify(outboxService).queryMessages(query, 1, 1);
        }
    }

    @Nested
    class PayTests {
        @Mock
        private RefundLedger ledger;

        @Mock
        private PlatformTransactionManager manager;

        private PayRequest preparePayment(boolean v2, Result<OrderInternalVO> response) {
            service.configure(ledger, manager);
            if (v2) {
                when(ledger.verify(payment.getOrderNo(), 1L)).thenReturn(new CheckoutV2.Source(
                        payment.getOrderNo(), 1L, CheckoutV2.Origin.V2, CheckoutV2.Phase.ACCEPTED,
                        null, "intent", CheckoutV2.Decision.COMMIT, 1L, Map.of(), null, 0));
            }
            when(orderClient.getOrderByOrderNo(payment.getOrderNo(), 1L)).thenReturn(response);
            PayRequest req = new PayRequest();
            req.setOrderNo(payment.getOrderNo());
            req.setOrderId(payment.getOrderId());
            req.setAmount(payment.getAmount());
            return req;
        }

        private OrderInternalVO payableOrder() {
            var order = buildOrder(payment.getOrderNo(), payment.getOrderId(), payment.getAmount(), 0);
            order.setPaymentExpiresAt(java.time.LocalDateTime.now().plusHours(1));
            return order;
        }

        private void assertRejected(PayRequest req) {
            assertThatThrownBy(() -> service.pay(1L, req))
                    .isInstanceOfSatisfying(BusinessException.class, ex ->
                            assertThat(ex.getErrorCode()).isEqualTo(PaymentErrorCode.PAYMENT_NOT_FOUND));
            verify(orderClient).getOrderByOrderNo(payment.getOrderNo(), 1L);
            verify(paymentMapper, never()).insert(any(Payment.class));
            verifyNoInteractions(manager, outboxService);
        }

        @ParameterizedTest
        @ValueSource(booleans = {false, true})
        void shouldRejectFailedResponseWithPayableOrder(boolean v2) {
            var response = Result.ok(payableOrder());
            response.setCode(500);
            assertRejected(preparePayment(v2, response));
        }

        @ParameterizedTest
        @ValueSource(booleans = {false, true})
        void shouldRejectWrongOrderNumber(boolean v2) {
            var order = payableOrder();
            order.setOrderNo("another-order");
            assertRejected(preparePayment(v2, Result.ok(order)));
        }

        @ParameterizedTest
        @ValueSource(booleans = {false, true})
        void shouldRejectWrongBuyer(boolean v2) {
            var order = payableOrder();
            order.setUserId(2L);
            assertRejected(preparePayment(v2, Result.ok(order)));
        }

        @ParameterizedTest
        @ValueSource(booleans = {false, true})
        void shouldRejectMissingOrderNumber(boolean v2) {
            var order = payableOrder();
            order.setOrderNo(null);
            assertRejected(preparePayment(v2, Result.ok(order)));
        }

        @ParameterizedTest
        @ValueSource(booleans = {false, true})
        void shouldRejectMissingBuyer(boolean v2) {
            var order = payableOrder();
            order.setUserId(null);
            assertRejected(preparePayment(v2, Result.ok(order)));
        }

        @ParameterizedTest
        @ValueSource(booleans = {false, true})
        void shouldCreatePaymentAndEnqueueOrderPaidMessage(boolean v2) {
            PayRequest req = preparePayment(v2, Result.ok(payableOrder()));
            when(paymentMapper.insert(any(Payment.class))).thenReturn(1);

            PaymentVO vo = service.pay(1L, req);

            verify(paymentMapper).insert(any(Payment.class));
            assertThat(vo.getPaymentNo()).isNotNull();
            assertThat(vo.getStatus()).isEqualTo(1);
            assertThat(vo.getStatusText()).isEqualTo("已支付");
            verify(outboxService).enqueue(
                    eq("payment"),
                    eq("202605091200000001"),
                    eq("order-paid"),
                    argThat((OrderPaidMessage message) ->
                            message != null
                                    && "202605091200000001".equals(message.getOrderNo())
                                    && Integer.valueOf(1).equals(message.getStatus())
                                    && message.getPaidAt() != null
                                    && message.getTransactionId() != null
                                    && !message.getTransactionId().isBlank()
                                    && "payment-paid:202605091200000001".equals(message.getIdempotencyKey())));
        }

        @Test
        void shouldRejectDuplicatePay() {
            when(paymentMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(payment);
            PayRequest req = new PayRequest();
            req.setOrderNo("202605091200000001");
            req.setOrderId(1L);
            req.setAmount(new BigDecimal("6999.00"));

            assertThatThrownBy(() -> service.pay(1L, req))
                    .isInstanceOf(BusinessException.class)
                    .extracting(e -> ((BusinessException) e).getErrorCode().getCode())
                    .isEqualTo(PaymentErrorCode.PAYMENT_ALREADY_PAID.getCode());
        }

        @Test
        void shouldRejectPaymentWhenOrderLookupFails() {
            when(paymentMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(null);
            when(orderClient.getOrderByOrderNo("202605091200000001", 1L)).thenReturn(Result.ok(null));

            PayRequest req = new PayRequest();
            req.setOrderNo("202605091200000001");
            req.setAmount(new BigDecimal("6999.00"));

            assertThatThrownBy(() -> service.pay(1L, req))
                    .isInstanceOfSatisfying(BusinessException.class, ex ->
                            assertThat(ex.getErrorCode()).isEqualTo(PaymentErrorCode.PAYMENT_NOT_FOUND));
        }

        @Test
        void shouldRejectPaymentWhenAmountDoesNotMatchOrderTotal() {
            when(paymentMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(null);
            when(orderClient.getOrderByOrderNo("202605091200000001", 1L))
                    .thenReturn(Result.ok(buildOrder("202605091200000001", 1L, new BigDecimal("6999.00"), 0)));

            PayRequest req = new PayRequest();
            req.setOrderNo("202605091200000001");
            req.setAmount(new BigDecimal("0.01"));

            assertThatThrownBy(() -> service.pay(1L, req))
                    .isInstanceOfSatisfying(BusinessException.class, ex ->
                            assertThat(ex.getErrorCode()).isEqualTo(PaymentErrorCode.REFUND_AMOUNT_INVALID));
        }

        @Test
        void shouldRejectPaymentWhenOrderIsNotPending() {
            when(paymentMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(null);
            when(orderClient.getOrderByOrderNo("202605091200000001", 1L))
                    .thenReturn(Result.ok(buildOrder("202605091200000001", 1L, new BigDecimal("6999.00"), 4)));

            PayRequest req = new PayRequest();
            req.setOrderNo("202605091200000001");
            req.setAmount(new BigDecimal("6999.00"));

            assertThatThrownBy(() -> service.pay(1L, req))
                    .isInstanceOfSatisfying(BusinessException.class, ex ->
                            assertThat(ex.getErrorCode()).isEqualTo(PaymentErrorCode.PAYMENT_NOT_PAID));
        }

        @Test
        void shouldFailPaymentWhenOutboxEnqueueFails() {
            when(paymentMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(null);
            when(paymentMapper.insert(any(Payment.class))).thenReturn(1);
            when(orderClient.getOrderByOrderNo("202605091200000001", 1L))
                    .thenReturn(Result.ok(buildOrder("202605091200000001", 1L, new BigDecimal("6999.00"), 0)));
            doThrow(new RuntimeException("outbox down")).when(outboxService)
                    .enqueue(eq("payment"), eq("202605091200000001"), eq("order-paid"), any(OrderPaidMessage.class));

            PayRequest req = new PayRequest();
            req.setOrderNo("202605091200000001");
            req.setAmount(new BigDecimal("6999.00"));

            assertThatThrownBy(() -> service.pay(1L, req))
                    .isInstanceOf(RuntimeException.class)
                    .hasMessageContaining("outbox down");
        }

        @Test
        void shouldTranslateDuplicateOrderInsertIntoAlreadyPaid() {
            when(paymentMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(null, payment);
            when(paymentMapper.insert(any(Payment.class)))
                    .thenThrow(new DuplicateKeyException("Duplicate entry '202605091200000001' for key 'uk_payment_order_no'"));
            when(orderClient.getOrderByOrderNo("202605091200000001", 1L))
                    .thenReturn(Result.ok(buildOrder("202605091200000001", 1L, new BigDecimal("6999.00"), 0)));

            PayRequest req = new PayRequest();
            req.setOrderNo("202605091200000001");
            req.setAmount(new BigDecimal("6999.00"));

            assertThatThrownBy(() -> service.pay(1L, req))
                    .isInstanceOf(BusinessException.class)
                    .extracting(e -> ((BusinessException) e).getErrorCode().getCode())
                    .isEqualTo(PaymentErrorCode.PAYMENT_ALREADY_PAID.getCode());
            verify(outboxService, never()).enqueue(any(), any(), any(), any(OrderPaidMessage.class));
        }

        @Test
        void shouldRethrowUnexpectedInsertIntegrityViolation() {
            when(paymentMapper.selectOne(any(LambdaQueryWrapper.class)))
                    .thenReturn((Payment) null)
                    .thenReturn((Payment) null);
            when(paymentMapper.insert(any(Payment.class)))
                    .thenThrow(new DataIntegrityViolationException("payment insert failed"));
            when(orderClient.getOrderByOrderNo("202605091200000001", 1L))
                    .thenReturn(Result.ok(buildOrder("202605091200000001", 1L, new BigDecimal("6999.00"), 0)));

            PayRequest req = new PayRequest();
            req.setOrderNo("202605091200000001");
            req.setAmount(new BigDecimal("6999.00"));

            assertThatThrownBy(() -> service.pay(1L, req))
                    .isInstanceOf(DataIntegrityViolationException.class)
                    .hasMessageContaining("payment insert failed");
            verify(outboxService, never()).enqueue(any(), any(), any(), any(OrderPaidMessage.class));
        }
    }

    @Nested
    class QueryTests {
        @Test
        void shouldQueryByOrderNo() {
            when(paymentMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(payment);

            PaymentVO vo = service.queryByOrderNo("202605091200000001");

            assertThat(vo.getPaymentNo()).isEqualTo("PAY202605091200000001");
            assertThat(vo.getOrderNo()).isEqualTo("202605091200000001");
            assertThat(vo.getStatusText()).isEqualTo("已支付");
        }

        @Test
        void shouldMapPaymentStatusesToReadableChineseText() {
            when(paymentMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(payment);
            Map<Integer, String> expectedStatusTexts = Map.of(
                    0, "待支付",
                    1, "已支付",
                    2, "退款中",
                    3, "已退款",
                    4, "已关闭");

            expectedStatusTexts.forEach((status, expectedText) -> {
                payment.setStatus(status);
                assertThat(service.queryByOrderNo(payment.getOrderNo()).getStatusText()).isEqualTo(expectedText);
            });

            payment.setStatus(99);
            assertThat(service.queryByOrderNo(payment.getOrderNo()).getStatusText()).isEqualTo("未知");
            payment.setStatus(null);
            assertThat(service.queryByOrderNo(payment.getOrderNo()).getStatusText()).isEqualTo("未知");
        }

        @Test
        void shouldThrowWhenUserScopedPaymentNotFound() {
            when(paymentMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(null);

            assertThatThrownBy(() -> service.queryByOrderNoForUser(1L, "xxx"))
                    .isInstanceOf(BusinessException.class)
                    .extracting(e -> ((BusinessException) e).getErrorCode().getCode())
                    .isEqualTo(PaymentErrorCode.PAYMENT_NOT_FOUND.getCode());
        }

        @Test
        void shouldIgnoreOrderNosFromFailedResponse() {
            Result<List<String>> failed = Result.fail(503, "unavailable");
            failed.setData(List.of("202605091200000001"));
            when(orderClient.listOrderNosByMerchant(2001L)).thenReturn(failed);
            assertEmptyMerchantPage();
        }

        @Test
        void shouldHandleMissingMerchantOrderResponse() {
            when(orderClient.listOrderNosByMerchant(2001L)).thenReturn(null);
            assertEmptyMerchantPage();
        }

        @Test
        void shouldHandleMissingMerchantOrderData() {
            when(orderClient.listOrderNosByMerchant(2001L)).thenReturn(Result.ok());
            assertEmptyMerchantPage();
        }

        @Test
        void shouldHandleEmptyMerchantOrders() {
            when(orderClient.listOrderNosByMerchant(2001L)).thenReturn(Result.ok(List.of()));
            assertEmptyMerchantPage();
        }

        @Test
        void shouldHandleMerchantOrderLookupException() {
            when(orderClient.listOrderNosByMerchant(2001L)).thenThrow(new IllegalStateException());
            assertEmptyMerchantPage();
        }

        private void assertEmptyMerchantPage() {
            Page<PaymentVO> page = service.listByMerchant(2001L, 1, 3, 17);

            verifyNoInteractions(paymentMapper);
            assertThat(page.getCurrent()).isEqualTo(3);
            assertThat(page.getSize()).isEqualTo(17);
            assertThat(page.getTotal()).isZero();
            assertThat(page.getRecords()).isEmpty();
        }

        @ParameterizedTest
        @NullSource
        @ValueSource(ints = 1)
        void shouldListPaymentsByMerchant(Integer status) {
            List<String> orderNos = List.of("202605091200000001", "202605091200000002");
            when(orderClient.listOrderNosByMerchant(2001L)).thenReturn(Result.ok(orderNos));
            when(paymentMapper.selectPage(any(Page.class), any(LambdaQueryWrapper.class)))
                    .thenAnswer(invocation -> {
                        Page<Payment> page = invocation.getArgument(0);
                        page.setRecords(Collections.singletonList(payment));
                        page.setTotal(35);
                        return page;
                    });

            Page<PaymentVO> page = service.listByMerchant(2001L, status, 3, 17);

            ArgumentCaptor<Page<Payment>> request = ArgumentCaptor.captor();
            ArgumentCaptor<LambdaQueryWrapper<Payment>> query = ArgumentCaptor.captor();
            verify(paymentMapper).selectPage(request.capture(), query.capture());
            assertThat(request.getValue().getCurrent()).isEqualTo(3);
            assertThat(request.getValue().getSize()).isEqualTo(17);
            var wrapper = query.getValue();
            String sql = wrapper.getSqlSegment().trim().replaceAll("\\s+", " ").replaceAll(" *, *", ",");
            assertThat(sql).contains("order_no IN").endsWith("ORDER BY created_at DESC,id DESC");
            var bindings = wrapper.getParamNameValuePairs().values();
            if (status == null) {
                assertThat(sql).doesNotContain("status");
                assertThat(bindings).containsExactlyInAnyOrderElementsOf(orderNos);
            } else {
                assertThat(sql).contains("AND status =");
                assertThat(bindings).containsExactlyInAnyOrder(orderNos.get(0), orderNos.get(1), status);
            }
            assertThat(page.getCurrent()).isEqualTo(3);
            assertThat(page.getSize()).isEqualTo(17);
            assertThat(page.getTotal()).isEqualTo(35);
            assertThat(page.getRecords()).extracting(PaymentVO::getOrderNo).containsExactly(orderNos.get(0));
        }
    }

    @Nested
    class MerchantRefundTests {
        private final String orderNo = "202605091200000001";
        private final String requestId = "merchant-12";
        private final BigDecimal amount = new BigDecimal("123.45");

        private RefundRequest request() {
            var request = new RefundRequest();
            request.setClientRequestId(requestId);
            request.setReason("  merchant refund  ");
            request.setAmount(amount);
            return request;
        }

        static List<Result<Boolean>> deniedOwnership() {
            var unavailable = Result.ok(true);
            unavailable.setCode(503);
            return Arrays.asList(null, unavailable, Result.ok(), Result.ok(false));
        }

        // Keep stubbed calls visible to verifyNoMoreInteractions under STRICT_STUBS.
        private void stubOwnership(Result<Boolean> response) {
            lenient().when(orderClient.merchantOwnsEntireOrder(2001L, orderNo)).thenReturn(response);
        }

        private void verifyDenied() {
            verify(orderClient).merchantOwnsEntireOrder(2001L, orderNo);
            verifyNoMoreInteractions(orderClient);
            verifyNoInteractions(paymentMapper, refundMapper, outboxService, rocketMQTemplate);
        }

        @ParameterizedTest
        @MethodSource("deniedOwnership")
        void rejectsRefundBeforePaymentLookup(Result<Boolean> response) {
            stubOwnership(response);

            assertThatThrownBy(() -> service.refundByMerchant(2001L, orderNo, request()))
                    .isInstanceOfSatisfying(BusinessException.class, ex ->
                            assertThat(ex.getErrorCode()).isEqualTo(PaymentErrorCode.PAYMENT_NOT_FOUND));
            verifyDenied();
        }

        @ParameterizedTest
        @MethodSource("deniedOwnership")
        void rejectsResultBeforeOutboxLookup(Result<Boolean> response) {
            stubOwnership(response);

            assertThatThrownBy(() -> service.manualRefundResultByMerchant(2001L, orderNo, requestId))
                    .isInstanceOfSatisfying(BusinessException.class, ex ->
                            assertThat(ex.getErrorCode()).isEqualTo(PaymentErrorCode.PAYMENT_NOT_FOUND));
            verifyDenied();
        }

        @Test
        void authorizesBeforePaymentLookupAndRefundCommand() {
            stubOwnership(Result.ok(true));
            lenient().when(paymentMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(payment);
            var command = new ManualRefundCommand(requestId, "merchant refund", amount, false);
            lenient().when(orderClient.requestManualRefund(orderNo, command)).thenReturn(Result.ok());

            PaymentVO result = service.refundByMerchant(2001L, orderNo, request());

            var calls = inOrder(orderClient, paymentMapper);
            calls.verify(orderClient).merchantOwnsEntireOrder(2001L, orderNo);
            ArgumentCaptor<LambdaQueryWrapper<Payment>> lookup = ArgumentCaptor.captor();
            calls.verify(paymentMapper).selectOne(lookup.capture());
            calls.verify(orderClient).requestManualRefund(orderNo, command);
            verifyNoMoreInteractions(orderClient, paymentMapper);
            verifyNoInteractions(refundMapper, outboxService, rocketMQTemplate);
            LambdaQueryWrapper<Payment> wrapper = lookup.getValue();
            assertThat(wrapper.getSqlSegment()).contains("order_no =");
            assertThat(wrapper.getParamNameValuePairs().values()).containsExactly(orderNo);
            assertThat(result).usingRecursiveComparison().ignoringFields("statusText").isEqualTo(payment);
            assertThat(result.getStatusText()).isEqualTo("已支付");
        }

        @Test
        void authorizesBeforeLocalResultLookup() {
            stubOwnership(Result.ok(true));
            var query = new OutboxQuery("manual-refund", "order-refunded", null, orderNo + ":" + requestId);
            var message = new OutboxMessage();
            message.setPayloadJson("""
                    {"refundStatus":"FAILED","refundNo":"REF-12","failureReason":"refund declined"}
                    """);
            var page = new Page<OutboxMessage>(1, 1);
            page.setRecords(List.of(message));
            lenient().when(outboxService.queryMessages(query, 1, 1)).thenReturn(page);

            var result = service.manualRefundResultByMerchant(2001L, orderNo, requestId);

            var calls = inOrder(orderClient, outboxService);
            calls.verify(orderClient).merchantOwnsEntireOrder(2001L, orderNo);
            calls.verify(outboxService).queryMessages(query, 1, 1);
            verifyNoMoreInteractions(orderClient, outboxService);
            verifyNoInteractions(paymentMapper, refundMapper, rocketMQTemplate);
            assertThat(result).isEqualTo(new ManualRefundResult("FAILED", "REF-12", "refund declined"));
        }
    }

    @Nested
    class RefundTests {
        @Test
        void adminRefundRequestsOrderGuardBeforeWritingAnyRefund() {
            when(paymentMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(payment);
            when(orderClient.requestManualRefund(eq(payment.getOrderNo()), any())).thenReturn(Result.ok());
            RefundRequest request = new RefundRequest();
            request.setReason("partial refund");
            request.setAmount(new BigDecimal("1000.00"));
            request.setClientRequestId("partial-1");

            service.refund(payment.getOrderNo(), request);

            verify(orderClient).requestManualRefund(payment.getOrderNo(),
                    new ManualRefundCommand("partial-1", "partial refund", new BigDecimal("1000.00"), false));
            verify(refundMapper, never()).insert(any(Refund.class));
        }

        @Nested
        class ManualRefundSubmissionFailures {
            private final RefundRequest request = new RefundRequest();
            private final ManualRefundCommand command = new ManualRefundCommand(
                    "partial-1", "partial refund", new BigDecimal("1000.00"), false);
            private String orderNo;

            @BeforeEach
            void prepareRefund() {
                orderNo = payment.getOrderNo();
                request.setClientRequestId("partial-1");
                request.setReason("  partial refund  ");
                request.setAmount(new BigDecimal("1000.00"));
                lenient().when(paymentMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(payment);
            }

            @Test
            void nullReplyReportsRefundRequestUnavailable() {
                lenient().when(orderClient.requestManualRefund(orderNo, command)).thenReturn(null);
                var error = PaymentErrorCode.REFUND_REQUEST_UNAVAILABLE;
                assertRefundError(error.getCode(), error.getMessage());
            }

            @Test
            void preservesOrderRejectionCodeAndMessage() {
                lenient().when(orderClient.requestManualRefund(orderNo, command))
                        .thenReturn(Result.fail(47921, "订单已关闭，拒绝手工退款"));
                assertRefundError(47921, "订单已关闭，拒绝手工退款");
            }

            @Test
            void propagatesOriginalClientException() {
                var failure = new IllegalStateException("order client unavailable");
                lenient().when(orderClient.requestManualRefund(orderNo, command)).thenThrow(failure);
                assertThatThrownBy(() -> service.refund(orderNo, request)).isSameAs(failure);
                verifySingleSubmission();
            }

            private void assertRefundError(int code, String message) {
                assertThatThrownBy(() -> service.refund(orderNo, request))
                        .isInstanceOfSatisfying(BusinessException.class, ex -> {
                            assertThat(ex.getErrorCode().getCode()).isEqualTo(code);
                            assertThat(ex.getMessage()).isEqualTo(message);
                        });
                verifySingleSubmission();
            }

            private void verifySingleSubmission() {
                ArgumentCaptor<LambdaQueryWrapper<Payment>> lookup = ArgumentCaptor.captor();
                verify(paymentMapper).selectOne(lookup.capture());
                verify(orderClient).requestManualRefund(orderNo, command);
                verifyNoMoreInteractions(paymentMapper, orderClient);
                verifyNoInteractions(refundMapper, outboxService, rocketMQTemplate);
            }
        }

        @Test
        void duplicateCompensationForPaidOrderWritesOneRefundAndOneResult() {
            var request = new CompensationRefundRequest(payment.getOrderNo(), "库存不足");
            var query = new OutboxQuery("compensation-refund", "order-refunded", null, request.orderNo());
            var results = new Page<OutboxMessage>(1, 1);
            when(paymentMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(payment);
            when(outboxService.queryMessages(query, 1, 1)).thenReturn(results);

            service.refundCompensation(request);
            results.setRecords(List.of(new OutboxMessage()));
            service.refundCompensation(request);

            assertThat(payment.getStatus()).isEqualTo(3);
            verify(paymentMapper).updateById(payment);
            verify(refundMapper).insert(any(Refund.class));
            verify(outboxService).enqueue(eq("compensation-refund"), eq(request.orderNo()), eq("order-refunded"),
                    argThat((OrderRefundedMessage message) ->
                            ("compensation-refund:" + request.orderNo()).equals(message.getIdempotencyKey())
                                    && payment.getAmount().compareTo(message.getRefundAmount()) == 0));
        }

        @Test
        void partialRefundLeavesPaymentPaid() {
            when(paymentMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(payment);
            when(outboxService.queryMessages(any(OutboxQuery.class), eq(1), eq(1))).thenReturn(new Page<>());
            String key = payment.getOrderNo() + ":partial-1";
            service.refundAfterSale(new AfterSaleRefundRequest(null, 1L, payment.getOrderNo(),
                    1L, "partial refund", 0, new BigDecimal("1000.00"), key));

            assertThat(payment.getStatus()).isEqualTo(1);
            verify(outboxService).enqueue(eq("manual-refund"), eq(key), eq("order-refunded"),
                    argThat((OrderRefundedMessage message) -> "PARTIAL".equals(message.getRefundType())
                            && new BigDecimal("1000.00").compareTo(message.getRefundAmount()) == 0
                            && new BigDecimal("1000.00").compareTo(message.getCumulativeRefundAmount()) == 0));
        }

        @Test
        void buyerRefundOfTheRemainingBalanceCompletesTheOrder() {
            when(paymentMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(payment);
            when(outboxService.queryMessages(any(OutboxQuery.class), eq(1), eq(1))).thenReturn(new Page<>());
            Refund previous = new Refund();
            previous.setAmount(new BigDecimal("1000.00"));
            when(refundMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(previous));

            service.refundAfterSale(new AfterSaleRefundRequest(123L, 1L, payment.getOrderNo(),
                    1L, "refund the remainder", 1, new BigDecimal("5999.00")));

            assertThat(payment.getStatus()).isEqualTo(3);
            verify(outboxService).enqueue(eq("after-sale"), eq("123:1"), eq("order-refunded"),
                    argThat((OrderRefundedMessage message) -> "FULL".equals(message.getRefundType())
                            && new BigDecimal("5999.00").compareTo(message.getRefundAmount()) == 0
                            && new BigDecimal("6999.00").compareTo(message.getCumulativeRefundAmount()) == 0));
        }

        @Test
        void precisionBeyondCentsIsRejectedBeforeRequestingAnOrderClaim() {
            when(paymentMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(payment);
            RefundRequest request = new RefundRequest();
            request.setReason("invalid amount");
            request.setAmount(new BigDecimal("6998.999"));

            assertThatThrownBy(() -> service.refund(payment.getOrderNo(), request))
                    .isInstanceOf(BusinessException.class)
                    .extracting(e -> ((BusinessException) e).getErrorCode().getCode())
                    .isEqualTo(PaymentErrorCode.REFUND_AMOUNT_INVALID.getCode());
            verify(orderClient, never()).requestManualRefund(anyString(), any());
        }

        @Test
        void shouldRejectRefundAmountGreaterThanPayment() {
            when(paymentMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(payment);

            RefundRequest req = new RefundRequest();
            req.setReason("over refund");
            req.setAmount(new BigDecimal("7000.00"));

            assertThatThrownBy(() -> service.refund("202605091200000001", req))
                    .isInstanceOf(BusinessException.class)
                    .extracting(e -> ((BusinessException) e).getErrorCode().getCode())
                    .isEqualTo(PaymentErrorCode.REFUND_AMOUNT_INVALID.getCode());
        }
    }

    @Nested
    class AdminOutboxTests {
        @Test
        void shouldListPaymentOutboxMessagesFromSharedOutbox() {
            Page<OutboxMessage> page = new Page<>(1, 10, 1);
            OutboxMessage message = new OutboxMessage();
            message.setId(2001L);
            message.setAggregateId("ORD-9");
            message.setTopic("order-paid");
            message.setStatus(3);
            message.setRetryCount(1);
            page.setRecords(List.of(message));
            when(outboxService.queryMessages(any(OutboxQuery.class), eq(1), eq(10))).thenReturn(page);

            Page<OutboxMessageVO> result = service.listOutbox(new OutboxQuery("payment", "order-paid", 3, "ORD-9"), 1, 10);

            assertThat(result.getRecords()).hasSize(1);
            assertThat(result.getRecords().getFirst().getTopic()).isEqualTo("order-paid");
            verify(outboxService).queryMessages(argThat(query ->
                    "payment".equals(query.getAggregateType())
                            && "order-paid".equals(query.getTopic())
                            && Integer.valueOf(3).equals(query.getStatus())
                            && "ORD-9".equals(query.getAggregateId())), eq(1), eq(10));
        }

        @Test
        void shouldReturnPaymentOutboxSummary() {
            when(outboxService.summarize(any(OutboxQuery.class))).thenReturn(new OutboxSummary(1, 0, 2, 3));

            OutboxSummary summary = service.getOutboxSummary(new OutboxQuery("payment", "order-paid", 3, "ORD-9"));

            assertThat(summary.getPendingCount()).isEqualTo(1);
            assertThat(summary.getFailedCount()).isEqualTo(3);
            verify(outboxService).summarize(argThat(query ->
                    "payment".equals(query.getAggregateType())
                            && "order-paid".equals(query.getTopic())
                            && Integer.valueOf(3).equals(query.getStatus())
                            && "ORD-9".equals(query.getAggregateId())));
        }

        @Test
        void shouldRetryPaymentOutboxMessage() {
            when(outboxService.retryMessage(2001L)).thenReturn(true);

            int affected = service.retryOutboxMessage(2001L);

            assertThat(affected).isEqualTo(1);
            verify(outboxService).retryMessage(2001L);
        }

        @Test
        void shouldReturnZeroWhenPaymentOutboxMessageRetryDidNothing() {
            when(outboxService.retryMessage(2002L)).thenReturn(false);

            int affected = service.retryOutboxMessage(2002L);

            assertThat(affected).isZero();
            verify(outboxService).retryMessage(2002L);
        }

        @Test
        void shouldRetryPaymentOutboxBatch() {
            when(outboxService.retryBatch(any(OutboxQuery.class), eq(20))).thenReturn(2);

            int affected = service.retryOutboxBatch(new OutboxQuery("payment", "order-paid", 3, "ORD-9"), 20);

            assertThat(affected).isEqualTo(2);
            verify(outboxService).retryBatch(argThat(query ->
                    "payment".equals(query.getAggregateType())
                            && "order-paid".equals(query.getTopic())
                            && Integer.valueOf(3).equals(query.getStatus())
                            && "ORD-9".equals(query.getAggregateId())), eq(20));
        }
    }

    private OrderInternalVO buildOrder(String orderNo, Long id, BigDecimal totalAmount, Integer status) {
        OrderInternalVO order = new OrderInternalVO();
        order.setId(id);
        order.setUserId(1L);
        order.setOrderNo(orderNo);
        order.setTotalAmount(totalAmount);
        order.setStatus(status);
        return order;
    }
}

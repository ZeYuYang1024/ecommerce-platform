package com.ecommerce.order.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ecommerce.common.config.JacksonConfig;
import com.ecommerce.common.constant.OrderStatus;
import com.ecommerce.order.controller.AfterSaleController;
import com.ecommerce.common.dto.AfterSaleRefundRequest;
import com.ecommerce.common.dto.OrderInventoryMessage;
import com.ecommerce.common.dto.OrderRefundedMessage;
import com.ecommerce.common.outbox.OutboxService;
import com.ecommerce.common.outbox.OutboxMessage;
import com.ecommerce.common.outbox.OutboxQuery;
import com.ecommerce.common.dto.ManualRefundCommand;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ecommerce.common.result.BusinessException;
import com.ecommerce.order.aftersale.interop.RefundShippingInterlock;
import com.ecommerce.order.client.ProductSpuClient;
import com.ecommerce.order.common.OrderErrorCode;
import com.ecommerce.order.entity.AfterSale;
import com.ecommerce.order.entity.Order;
import com.ecommerce.order.entity.OrderItem;
import com.ecommerce.order.fulfillment.evidence.ShippingEvidence;
import com.ecommerce.order.mapper.AfterSaleMapper;
import com.ecommerce.order.mapper.OrderItemMapper;
import com.ecommerce.order.mapper.OrderMapper;
import com.ecommerce.order.settlement.CheckoutLedger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.json.JsonMapper;
import org.springframework.test.util.ReflectionTestUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class AfterSaleServiceTest {
    @Mock private OrderMapper orders;
    @Mock private OrderItemMapper items;
    @Mock private AfterSaleMapper cases;
    @Mock private ShippingEvidence shippingEvidence;
    @Mock private ProductSpuClient catalog;
    @Mock private OutboxService outbox;
    private AfterSaleService service;

    @BeforeEach
    void setUp() {
        service = new AfterSaleService(orders, items, cases, shippingEvidence,
                new RefundShippingInterlock(cases), catalog, outbox);
    }

    private static final OutboxQuery REJECTION =
            new OutboxQuery("manual-refund", "manual-refund-rejected", null, "ORDER-1:original");
    private static final OutboxQuery REQUEST =
            new OutboxQuery("manual-refund", AfterSaleRefundRequest.TOPIC, null, "ORDER-1:original");

    @Mock private CheckoutLedger ledger;

    private void stubHistory(boolean rejected, boolean requested) {
        when(outbox.queryMessages(any(), eq(1), eq(1))).thenAnswer(call -> {
            OutboxQuery query = call.getArgument(0);
            var page = new Page<OutboxMessage>(1, 1);
            if ((rejected && REJECTION.equals(query)) || (requested && REQUEST.equals(query))) {
                page.setRecords(List.of(new OutboxMessage()));
            }
            return page;
        });
    }

    private void verifyHistory(boolean rejectionOnly) {
        var expected = rejectionOnly ? List.of(REJECTION) : List.of(REJECTION, REQUEST);
        var queries = ArgumentCaptor.forClass(OutboxQuery.class);
        verify(outbox, times(expected.size())).queryMessages(queries.capture(), eq(1), eq(1));
        assertThat(queries.getAllValues()).containsExactlyElementsOf(expected);
        verifyNoMoreInteractions(outbox);
    }

    @ParameterizedTest
    @CsvSource({"true,true,REJECTED", "false,true,PENDING", "false,false,UNKNOWN"})
    void manualRefundStateV1(boolean rejected, boolean requested, String state) throws Exception {
        stubHistory(rejected, requested);
        var controller = new AfterSaleController(service, service, null, null);
        try (var context = new AnnotationConfigApplicationContext(JacksonConfig.class)) {
            var mapper = context.getBean(JsonMapper.class);
            var mvc = MockMvcBuilders.standaloneSetup(controller)
                    .setMessageConverters(new JacksonJsonHttpMessageConverter(mapper)).build();
            var sample = new ClassPathResource("contracts/manual-refund-state-v1.json");
            var expected = mapper.readTree(sample.getContentAsByteArray()).required(state);

            var response = mvc.perform(get("/api/v1/internal/orders/{orderNo}/manual-refunds/{requestId}",
                            "ORDER-1", "original"))
                    .andExpect(status().isOk()).andReturn().getResponse();
            assertThat(mapper.readTree(response.getContentAsByteArray())).isEqualTo(expected);
            verifyHistory(rejected);
        }
    }

    @ParameterizedTest
    @CsvSource({"true,true,REJECTED", "false,true,PENDING", "false,false,UNKNOWN"})
    void manualRefundStateChecksRejectionFirst(boolean rejected, boolean requested, String state) {
        stubHistory(rejected, requested);

        assertThat(service.manualRefundState("ORDER-1", "original")).isEqualTo(state);

        verifyHistory(rejected);
    }

    @ParameterizedTest
    @CsvSource({"true,original", "false,original", "false,other"})
    void manualRefundReplayDoesNotWrite(boolean rejected, String currentId) {
        ReflectionTestUtils.setField(service, "ledger", ledger);
        Order order = paidOrder();
        order.setManualRefundKey("ORDER-1:" + currentId);
        when(orders.selectOne(any(LambdaQueryWrapper.class))).thenReturn(order);
        stubHistory(rejected, true);
        var command = new ManualRefundCommand("original", "测试", BigDecimal.ONE, false);

        if (rejected) {
            assertThatThrownBy(() -> service.requestManualRefund("ORDER-1", command))
                    .isInstanceOfSatisfying(BusinessException.class,
                            error -> assertThat(error.getErrorCode()).isEqualTo(OrderErrorCode.MANUAL_REFUND_INVALID));
        } else {
            service.requestManualRefund("ORDER-1", command);
        }

        verify(orders).selectOne(any(LambdaQueryWrapper.class));
        verifyNoMoreInteractions(orders, ledger);
        verifyHistory("original".equals(currentId));
    }

    @Test
    void rejectedManualRefundStaysRejectedForTheOriginalRequestId() {
        var empty = new Page<OutboxMessage>(1, 1);
        var recorded = new Page<OutboxMessage>(1, 1);
        recorded.setRecords(List.of(new OutboxMessage()));
        when(outbox.queryMessages(REJECTION, 1, 1)).thenReturn(empty, recorded);
        when(outbox.queryMessages(REQUEST, 1, 1)).thenReturn(empty);
        when(orders.selectOne(any(LambdaQueryWrapper.class))).thenReturn(paidOrder());
        var command = new ManualRefundCommand("original", "测试", new BigDecimal("11"), false);

        assertThatThrownBy(() -> service.requestManualRefund("ORDER-1", command)).isInstanceOf(BusinessException.class);
        assertThat(service.manualRefundState("ORDER-1", "original")).isEqualTo("REJECTED");
        assertThatThrownBy(() -> service.requestManualRefund("ORDER-1", command)).isInstanceOf(BusinessException.class);
        verify(outbox).recordCompleted("manual-refund", "ORDER-1:original", "manual-refund-rejected",
                OrderErrorCode.MANUAL_REFUND_INVALID.getMessage());
        verify(orders, never()).setManualRefundKey(anyLong(), anyString());
    }

    @Test
    void rejectsBuyerApplicationAfterShippingWasClaimed() {
        when(orders.selectOne(any(LambdaQueryWrapper.class))).thenReturn(paidOrder());
        when(shippingEvidence.reconcileClaimsAndCheckShipping(1L)).thenReturn(true);

        assertThatThrownBy(() -> service.apply(9L, "ORDER-1", "购买有误"))
                .isInstanceOf(BusinessException.class)
                .extracting(error -> ((BusinessException) error).getErrorCode())
                .isEqualTo(OrderErrorCode.AFTER_SALE_NOT_ELIGIBLE);
        verify(cases, never()).insert(any(AfterSale.class));
    }

    @Test
    void rejectsReviewByADifferentMerchant() {
        when(cases.selectOne(any(LambdaQueryWrapper.class))).thenReturn(application(AfterSale.Status.PENDING));

        assertThatThrownBy(() -> service.review(777L, 11L, true, null))
                .isInstanceOf(BusinessException.class)
                .extracting(error -> ((BusinessException) error).getErrorCode())
                .isEqualTo(OrderErrorCode.AFTER_SALE_NOT_FOUND);
        verify(cases, never()).updateById(any(AfterSale.class));
    }

    @Test
    void aRepeatedRefundOutcomeReleasesStockOnlyOnce() {
        AfterSale application = application(AfterSale.Status.REFUNDING);
        when(orders.selectOne(any(LambdaQueryWrapper.class))).thenReturn(paidOrder());
        when(cases.selectOne(any(LambdaQueryWrapper.class))).thenReturn(application);
        when(orders.transitionStatus(1L, OrderStatus.PAID, OrderStatus.REFUNDED)).thenReturn(true);
        OrderItem item = new OrderItem();
        item.setSkuId(3L);
        item.setQuantity(2);
        when(items.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(item));
        var outcome = new OrderRefundedMessage("REF-1", "ORDER-1", 9L, new BigDecimal("10.00"),
                "FULL", "SUCCESS", LocalDateTime.now(), "refund-result", 11L, null, 0);

        service.finish(outcome);
        service.finish(outcome);

        assertThat(application.getStatus()).isEqualTo(AfterSale.Status.REFUNDED);
        assertThat(application.getRefundNo()).isEqualTo("REF-1");
        verify(outbox, times(1)).enqueue(eq("after-sale"), eq("ORDER-1"), eq(AfterSaleService.RELEASE_TOPIC),
                any(OrderInventoryMessage.class));
    }

    @Test
    void retryUsesNewAttemptAndLateFailureDoesNotReplaceIt() {
        AfterSale application = application(AfterSale.Status.FAILED);
        application.setRefundAttempt(1);
        application.setFailureReason("旧错误");
        when(cases.selectById(11L)).thenReturn(application);
        when(orders.selectOne(any(LambdaQueryWrapper.class))).thenReturn(paidOrder());
        when(cases.selectOne(any(LambdaQueryWrapper.class))).thenReturn(application);

        service.retryRefund(11L);
        service.finish(new OrderRefundedMessage(null, "ORDER-1", 9L, null, "FULL", "FAILED",
                LocalDateTime.now(), null, 11L, "旧错误", 1));

        assertThat(application.getRefundAttempt()).isEqualTo(2);
        assertThat(application.getStatus()).isEqualTo(AfterSale.Status.REFUNDING);
        assertThat(application.getFailureReason()).isNull();
        verify(outbox).enqueue(eq("after-sale"), eq("ORDER-1"), eq(AfterSaleRefundRequest.TOPIC),
                argThat((AfterSaleRefundRequest request) -> request.refundAttempt() == 2));
    }

    @Test
    void recordsPaymentSuccessWithoutStockReleaseWhenOrderHasShipped() {
        Order shipped = paidOrder();
        shipped.setStatus(OrderStatus.SHIPPED);
        AfterSale application = application(AfterSale.Status.REFUNDING);
        when(orders.selectOne(any(LambdaQueryWrapper.class))).thenReturn(shipped);
        when(cases.selectOne(any(LambdaQueryWrapper.class))).thenReturn(application);

        service.finish(outcome("FULL", "10.00", 11L));

        assertThat(application.getStatus()).isEqualTo(AfterSale.Status.REFUNDED);
        assertThat(application.getFailureReason()).contains("订单状态迁移失败");
        verify(orders, never()).transitionStatus(any(), org.mockito.ArgumentMatchers.anyInt(),
                org.mockito.ArgumentMatchers.anyInt());
        verify(outbox, never()).enqueue(any(), any(), any(), any());
    }

    @Test
    void manualFullRefundAfterShippingTransitionsOrderWithoutReleasingReservedStock() {
        Order shipped = paidOrder();
        shipped.setStatus(OrderStatus.SHIPPED);
        shipped.setManualRefundKey("manual-refund-1");
        when(orders.selectOne(any(LambdaQueryWrapper.class))).thenReturn(shipped);
        when(cases.selectOne(any(LambdaQueryWrapper.class))).thenReturn(null);
        when(orders.transitionStatus(1L, OrderStatus.SHIPPED, OrderStatus.REFUNDED)).thenReturn(true);
        OrderRefundedMessage outcome = new OrderRefundedMessage("REF-1", "ORDER-1", 9L,
                new BigDecimal("10.00"), "FULL", "SUCCESS", LocalDateTime.now(), "manual-result",
                null, null, null, new BigDecimal("10.00"), "manual-refund-1");

        service.finish(outcome);

        verify(orders).transitionStatus(1L, OrderStatus.SHIPPED, OrderStatus.REFUNDED);
        verify(orders).setManualRefundKey(1L, null);
        verify(items, never()).selectList(any(LambdaQueryWrapper.class));
        verify(outbox, never()).enqueue(any(), any(), any(), any());
    }

    @Test
    void stopsOnInvalidRefundAmountAndRecordsFailure() {
        AfterSale application = application(AfterSale.Status.REFUNDING);
        when(orders.selectOne(any(LambdaQueryWrapper.class))).thenReturn(paidOrder());
        when(cases.selectOne(any(LambdaQueryWrapper.class))).thenReturn(application);

        service.finish(outcome("FULL", "9.00", 11L));

        assertThat(application.getStatus()).isEqualTo(AfterSale.Status.FAILED);
        assertThat(application.getFailureReason()).contains("金额");
        verify(outbox, never()).enqueue(any(), any(), any(), any());
    }

    @Test
    void manualPartialLeavesOrderPaidButManualFullTransitions() {
        when(orders.selectOne(any(LambdaQueryWrapper.class))).thenReturn(paidOrder());
        when(orders.transitionStatus(1L, OrderStatus.PAID, OrderStatus.REFUNDED)).thenReturn(true);
        when(items.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of());

        service.finish(outcome("PARTIAL", "9.00", null));
        service.finish(outcome("FULL", "10.00", null));

        verify(orders).transitionStatus(1L, OrderStatus.PAID, OrderStatus.REFUNDED);
        verify(outbox).enqueue(eq("after-sale"), eq("ORDER-1"), eq(AfterSaleService.RELEASE_TOPIC),
                any(OrderInventoryMessage.class));
    }

    private OrderRefundedMessage outcome(String type, String amount, Long caseId) {
        return new OrderRefundedMessage("REF-1", "ORDER-1", 9L, new BigDecimal(amount),
                type, "SUCCESS", LocalDateTime.now(), "refund-result", caseId, null, 0);
    }

    private Order paidOrder() {
        Order order = new Order();
        order.setId(1L);
        order.setUserId(9L);
        order.setOrderNo("ORDER-1");
        order.setStatus(OrderStatus.PAID);
        order.setInventoryReserved(true);
        order.setTotalAmount(new BigDecimal("10.00"));
        return order;
    }

    private AfterSale application(AfterSale.Status status) {
        AfterSale application = new AfterSale();
        application.setId(11L);
        application.setOrderId(1L);
        application.setOrderNo("ORDER-1");
        application.setMerchantId(7L);
        application.setUserId(9L);
        application.setAmount(new BigDecimal("10.00"));
        application.setStatus(status);
        return application;
    }
}

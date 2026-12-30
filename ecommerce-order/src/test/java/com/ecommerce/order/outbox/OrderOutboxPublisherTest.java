package com.ecommerce.order.outbox;

import com.ecommerce.common.dto.AfterSaleRefundRequest;
import com.ecommerce.common.dto.CompensationRefundRequest;
import com.ecommerce.common.dto.CouponReleaseMessage;
import com.ecommerce.common.dto.OrderInventoryMessage;
import com.ecommerce.common.dto.OrderItemMessage;
import com.ecommerce.common.dto.RecommendationSignal;
import com.ecommerce.common.dto.SeckillStockReleaseMessage;
import com.ecommerce.common.outbox.OutboxLease;
import com.ecommerce.common.outbox.OutboxMessage;
import com.ecommerce.common.outbox.OutboxService;
import com.ecommerce.common.outbox.OutboxPersistenceException;
import org.apache.rocketmq.client.producer.SendResult;
import org.apache.rocketmq.client.producer.SendStatus;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.json.JsonMapper;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OrderOutboxPublisherTest {
    private static final String TOPIC = "order-created";
    private static final OutboxLease LEASE = new OutboxLease(10L, LocalDateTime.of(2026, 5, 28, 10, 2), 0);

    @Mock
    private OutboxService outboxService;

    @Mock
    private RocketMQTemplate rocketMQTemplate;

    @Mock
    private JsonMapper jsonMapper;

    private OrderOutboxPublisher publisher;

    @BeforeEach
    void setUp() {
        publisher = new OrderOutboxPublisher(outboxService, rocketMQTemplate, jsonMapper, 50);
    }

    @Test
    void publishPendingShouldSendAndMarkSent() throws Exception {
        OutboxMessage message = new OutboxMessage();
        message.setId(1L);
        message.setTopic("order-created");
        message.setPayloadJson("{\"orderNo\":\"ORD-1\",\"items\":[]}");
        when(outboxService.loadPendingBatch(50)).thenReturn(List.of(message));
        OutboxLease lease = new OutboxLease(message.getId(), LEASE.leaseUntil(), 0);
        when(outboxService.markSending(message)).thenReturn(Optional.of(lease));
        when(jsonMapper.readValue(message.getPayloadJson(), OrderInventoryMessage.class))
                .thenReturn(new OrderInventoryMessage("ORD-1", List.of()));

        when(rocketMQTemplate.syncSend(eq("order-created"), any(OrderInventoryMessage.class))).thenReturn(sendResult(SendStatus.SEND_OK));

        publisher.publishPending();

        verify(rocketMQTemplate).syncSend(eq("order-created"), any(OrderInventoryMessage.class));
        verify(outboxService).markSent(lease);
    }

    @Test
    void publishPendingShouldSendRecommendationPayloadForItsTopic() {
        var signal = new RecommendationSignal("ORD-1", RecommendationSignal.Type.PAID, 2L, List.of(3L), null, 4L);
        var mapper = JsonMapper.builder().build();
        var message = new OutboxMessage();
        message.setId(1L);
        message.setTopic(RecommendationSignal.TOPIC);
        message.setPayloadJson(mapper.writeValueAsString(signal));
        when(outboxService.loadPendingBatch(50)).thenReturn(List.of(message));
        OutboxLease lease = new OutboxLease(message.getId(), LEASE.leaseUntil(), 0);
        when(outboxService.markSending(message)).thenReturn(Optional.of(lease));

        when(rocketMQTemplate.syncSend(RecommendationSignal.TOPIC, signal)).thenReturn(sendResult(SendStatus.SEND_OK));

        new OrderOutboxPublisher(outboxService, rocketMQTemplate, mapper, 50).publishPending();

        verify(rocketMQTemplate).syncSend(RecommendationSignal.TOPIC, signal);
        verify(outboxService).markSent(lease);
    }

    @Test
    void shouldMarkPaidRecommendationSentOnlyForTheClaimedLease() {
        when(outboxService.markSent(same(LEASE))).thenReturn(true);

        publishAndVerifyPaidRecommendation(sendResult(SendStatus.SEND_OK));

        verify(outboxService).markSent(same(LEASE));
        verifyNoMoreInteractions(outboxService);
    }

    @ParameterizedTest
    @MethodSource("unconfirmedResults")
    void shouldFailOnlyTheClaimedLeaseForUnconfirmedPaidRecommendation(SendResult result, String status) {
        String reason = "RocketMQ send unconfirmed: " + status;
        when(outboxService.markFailed(same(LEASE), eq(reason))).thenReturn(true);

        publishAndVerifyPaidRecommendation(result);

        verify(outboxService).markFailed(same(LEASE), eq(reason));
        verifyNoMoreInteractions(outboxService);
    }

    private void publishAndVerifyPaidRecommendation(SendResult result) {
        var payload = publishAndCapture("recommendation-signal", """
                {"eventId":"ORD-971","type":"PAID","userId":71,"spuIds":[903,802],
                 "skuId":null,"occurredAtMillis":1735000000123}
                """, result);
        assertThat(payload).isExactlyInstanceOf(RecommendationSignal.class);
        var signal = (RecommendationSignal) payload;
        assertThat(signal.eventId()).isEqualTo("ORD-971");
        assertThat(signal.type()).isEqualTo(RecommendationSignal.Type.PAID);
        assertThat(signal.userId()).isEqualTo(71L);
        assertThat(signal.spuIds()).containsExactly(903L, 802L);
        assertThat(signal.skuId()).isNull();
        assertThat(signal.occurredAtMillis()).isEqualTo(1735000000123L);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void shouldMarkAfterSaleRefundSentOnlyForTheClaimedLease(boolean manual) {
        when(outboxService.markSent(same(LEASE))).thenReturn(true);

        publishAndVerifyAfterSaleRefund(sendResult(SendStatus.SEND_OK), manual);

        verify(outboxService).markSent(same(LEASE));
        verifyNoMoreInteractions(outboxService);
    }

    @ParameterizedTest
    @MethodSource("unconfirmedAfterSaleRefunds")
    void shouldFailOnlyTheClaimedLeaseForUnconfirmedAfterSaleRefund(SendResult result, String status, boolean manual) {
        String reason = "RocketMQ send unconfirmed: " + status;
        when(outboxService.markFailed(same(LEASE), eq(reason))).thenReturn(true);

        publishAndVerifyAfterSaleRefund(result, manual);

        verify(outboxService).markFailed(same(LEASE), eq(reason));
        verifyNoMoreInteractions(outboxService);
    }

    private static Stream<Arguments> unconfirmedAfterSaleRefunds() {
        return unconfirmedResults().flatMap(result -> {
            Object[] args = result.get();
            return Stream.of(Arguments.of(args[0], args[1], false), Arguments.of(args[0], args[1], true));
        });
    }

    private void publishAndVerifyAfterSaleRefund(SendResult result, boolean manual) {
        String json = manual ? """
                {"afterSaleId":null,"orderId":102,"orderNo":"O-2","userId":56,
                 "reason":"手工退款","refundAttempt":0,"amount":8.67,"manualRefundKey":"O-2:m-02"}
                """ : """
                {"afterSaleId":91,"orderId":101,"orderNo":"O-1","userId":55,
                 "reason":"退货","refundAttempt":2,"amount":12.35,"manualRefundKey":null}
                """;
        var payload = publishAndCapture("after-sale-refund-requested", json, result);
        assertThat(payload).isExactlyInstanceOf(AfterSaleRefundRequest.class);
        var request = (AfterSaleRefundRequest) payload;
        assertThat(request.afterSaleId()).isEqualTo(manual ? null : 91L);
        assertThat(request.orderId()).isEqualTo(manual ? 102L : 101L);
        assertThat(request.orderNo()).isEqualTo(manual ? "O-2" : "O-1");
        assertThat(request.userId()).isEqualTo(manual ? 56L : 55L);
        assertThat(request.reason()).isEqualTo(manual ? "手工退款" : "退货");
        assertThat(request.refundAttempt()).isEqualTo(manual ? 0 : 2);
        assertThat(request.amount()).isEqualByComparingTo(manual ? "8.67" : "12.35");
        assertThat(request.manualRefundKey()).isEqualTo(manual ? "O-2:m-02" : null);
        assertThat(request.manual()).isEqualTo(manual);
        assertThat(request.outcomeKey()).isEqualTo(manual ? "O-2:m-02" : "91:2");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void shouldMarkCompensationRefundSentOnlyForTheClaimedLease(boolean replay) {
        when(outboxService.markSent(same(LEASE))).thenReturn(true);

        publishAndVerifyCompensationRefund(sendResult(SendStatus.SEND_OK), replay);

        verify(outboxService).markSent(same(LEASE));
        verifyNoMoreInteractions(outboxService);
    }

    @ParameterizedTest
    @MethodSource("unconfirmedResults")
    void shouldFailOnlyTheClaimedLeaseForUnconfirmedCompensationRefund(SendResult result, String status) {
        String reason = "RocketMQ send unconfirmed: " + status;
        when(outboxService.markFailed(same(LEASE), eq(reason))).thenReturn(true);

        publishAndVerifyCompensationRefund(result, false);

        verify(outboxService).markFailed(same(LEASE), eq(reason));
        verifyNoMoreInteractions(outboxService);
    }

    private void publishAndVerifyCompensationRefund(SendResult result, boolean replay) {
        String json = replay ? """
                {"orderNo":"PAY-RETRY","reason":"管理员重试订单补偿退款","replay":true}
                """ : """
                {"orderNo":"PAY-EXPIRE","reason":"订单在支付确认前已取消","replay":false}
                """;
        var payload = publishAndCapture("order-refund-required", json, result);
        assertThat(payload).isExactlyInstanceOf(CompensationRefundRequest.class);
        var request = (CompensationRefundRequest) payload;
        assertThat(request.orderNo()).isEqualTo(replay ? "PAY-RETRY" : "PAY-EXPIRE");
        assertThat(request.reason()).isEqualTo(replay ? "管理员重试订单补偿退款" : "订单在支付确认前已取消");
        assertThat(request.replay()).isEqualTo(replay);
    }

    @Test
    void shouldMarkCouponReleaseSentOnlyForTheClaimedLease() {
        when(outboxService.markSent(same(LEASE))).thenReturn(true);

        publishAndVerifyCouponRelease(sendResult(SendStatus.SEND_OK));

        verify(outboxService).markSent(same(LEASE));
        verifyNoMoreInteractions(outboxService);
    }

    @ParameterizedTest
    @MethodSource("unconfirmedResults")
    void shouldFailOnlyTheClaimedLeaseForUnconfirmedCouponRelease(SendResult result, String status) {
        String reason = "RocketMQ send unconfirmed: " + status;
        when(outboxService.markFailed(same(LEASE), eq(reason))).thenReturn(true);

        publishAndVerifyCouponRelease(result);

        verify(outboxService).markFailed(same(LEASE), eq(reason));
        verifyNoMoreInteractions(outboxService);
    }

    @Test
    void shouldMarkSeckillStockReleaseSentOnlyForTheClaimedLease() {
        when(outboxService.markSent(same(LEASE))).thenReturn(true);

        publishAndVerifySeckillStockRelease(sendResult(SendStatus.SEND_OK));

        verify(outboxService).markSent(same(LEASE));
        verifyNoMoreInteractions(outboxService);
    }

    @ParameterizedTest
    @MethodSource("unconfirmedResults")
    void shouldFailOnlyTheClaimedLeaseForUnconfirmedSeckillStockRelease(SendResult result, String status) {
        String reason = "RocketMQ send unconfirmed: " + status;
        when(outboxService.markFailed(same(LEASE), eq(reason))).thenReturn(true);

        publishAndVerifySeckillStockRelease(result);

        verify(outboxService).markFailed(same(LEASE), eq(reason));
        verifyNoMoreInteractions(outboxService);
    }

    @Test
    void shouldMarkStockConsumptionSentOnlyForTheClaimedLease() {
        when(outboxService.markSent(same(LEASE))).thenReturn(true);

        publishAndVerifyStockConsumption(sendResult(SendStatus.SEND_OK));

        verify(outboxService).markSent(same(LEASE));
        verifyNoMoreInteractions(outboxService);
    }

    @ParameterizedTest
    @MethodSource("unconfirmedResults")
    void shouldFailOnlyTheClaimedLeaseForUnconfirmedStockConsumption(SendResult result, String status) {
        String reason = "RocketMQ send unconfirmed: " + status;
        when(outboxService.markFailed(same(LEASE), eq(reason))).thenReturn(true);

        publishAndVerifyStockConsumption(result);

        verify(outboxService).markFailed(same(LEASE), eq(reason));
        verifyNoMoreInteractions(outboxService);
    }

    private void publishAndVerifyStockConsumption(SendResult result) {
        var payload = publishAndCapture("order-stock-consumed", """
                {"orderNo":"ORD-91","items":[{"skuId":4294967311,"quantity":2},{"skuId":22,"quantity":3}]}
                """, result);
        assertThat(payload).isExactlyInstanceOf(OrderInventoryMessage.class);
        assertThat(payload).isEqualTo(new OrderInventoryMessage("ORD-91", null, null, List.of(
                new OrderItemMessage(4294967311L, 2), new OrderItemMessage(22L, 3))));
    }

    private void publishAndVerifyCouponRelease(SendResult result) {
        var payload = publishAndCapture("coupon-release", "{\"userCouponId\":\"901\",\"orderNo\":\"ORD-C7\"}", result);
        assertThat(payload).isExactlyInstanceOf(CouponReleaseMessage.class);
        var release = (CouponReleaseMessage) payload;
        assertThat(release.getUserCouponId()).isEqualTo(901L);
        assertThat(release.getOrderNo()).isEqualTo("ORD-C7");
    }

    private void publishAndVerifySeckillStockRelease(SendResult result) {
        var payload = publishAndCapture("seckill-stock-release", "{\"itemId\":4294967311,\"orderNo\":\"SK-91\"}", result);
        assertThat(payload).isExactlyInstanceOf(SeckillStockReleaseMessage.class);
        var release = (SeckillStockReleaseMessage) payload;
        assertThat(release.getItemId()).isEqualTo(4294967311L);
        assertThat(release.getOrderNo()).isEqualTo("SK-91");
    }

    private Object publishAndCapture(String topic, String json, SendResult result) {
        var message = new OutboxMessage();
        message.setId(LEASE.messageId());
        message.setTopic(topic);
        message.setPayloadJson(json);
        when(outboxService.loadPendingBatch(50)).thenReturn(List.of(message));
        when(outboxService.markSending(message)).thenReturn(Optional.of(LEASE));
        when(rocketMQTemplate.syncSend(any(String.class), any(Object.class))).thenReturn(result);

        runPublisher();

        var destination = ArgumentCaptor.forClass(String.class);
        var payload = ArgumentCaptor.forClass(Object.class);
        verify(rocketMQTemplate).syncSend(destination.capture(), payload.capture());
        verifyNoMoreInteractions(rocketMQTemplate);
        assertThat(destination.getValue()).isEqualTo(topic);
        verify(outboxService).loadPendingBatch(50);
        verify(outboxService).markSending(same(message));
        return payload.getValue();
    }

    @Test
    void publishPendingShouldRecordFailure() throws Exception {
        OutboxMessage message = new OutboxMessage();
        message.setId(1L);
        message.setTopic("order-cancelled");
        message.setPayloadJson("{\"orderNo\":\"ORD-1\",\"items\":[]}");
        when(outboxService.loadPendingBatch(50)).thenReturn(List.of(message));
        OutboxLease lease = new OutboxLease(message.getId(), LEASE.leaseUntil(), 0);
        when(outboxService.markSending(message)).thenReturn(Optional.of(lease));
        when(jsonMapper.readValue(message.getPayloadJson(), OrderInventoryMessage.class))
                .thenReturn(new OrderInventoryMessage("ORD-1", List.of()));
        doThrow(new RuntimeException("mq down")).when(rocketMQTemplate)
                .syncSend(eq("order-cancelled"), any(OrderInventoryMessage.class));

        publisher.publishPending();

        verify(outboxService).markFailed(eq(lease), contains("mq down"));
    }

    @Test
    void shouldSkipSendWhenAnotherInstanceClaimsTheRow() {
        OutboxMessage message = candidate();
        when(outboxService.markSending(message)).thenReturn(Optional.empty());

        runPublisher();

        verifyNoInteractions(rocketMQTemplate);
        verify(outboxService, never()).markSent(any());
        verify(outboxService, never()).markFailed(any(), any());
    }

    @ParameterizedTest
    @MethodSource("unconfirmedResults")
    void shouldRetryWhenRocketMqDoesNotConfirm(SendResult result, String status) {
        OutboxMessage message = candidate();
        when(outboxService.markSending(message)).thenReturn(Optional.of(LEASE));
        when(rocketMQTemplate.syncSend(eq(TOPIC), any(OrderInventoryMessage.class))).thenReturn(result);

        runPublisher();

        verify(outboxService).markFailed(LEASE, "RocketMQ send unconfirmed: " + status);
        verify(outboxService, never()).markSent(any());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void shouldNotMarkAnAcknowledgedSendFailedWhenTheCompletionDoesNotSucceed(boolean databaseError) {
        OutboxMessage message = candidate();
        when(outboxService.markSending(message)).thenReturn(Optional.of(LEASE));
        when(rocketMQTemplate.syncSend(eq(TOPIC), any(OrderInventoryMessage.class))).thenReturn(sendResult(SendStatus.SEND_OK));
        if (databaseError) {
            var failure = new OutboxPersistenceException("markSent", new IllegalStateException("DB unavailable"));
            when(outboxService.markSent(LEASE)).thenThrow(failure);
            assertThatThrownBy(this::runPublisher).isSameAs(failure);
        } else {
            when(outboxService.markSent(LEASE)).thenReturn(false);
            runPublisher();
        }

        verify(outboxService).markSent(LEASE);
        verify(outboxService, never()).markFailed(any(), any());
    }

    private OutboxMessage candidate() {
        OutboxMessage message = new OutboxMessage();
        message.setId(LEASE.messageId());
        message.setTopic(TOPIC);
        message.setPayloadJson("{\"orderNo\":\"ORD-TEST\",\"items\":[]}");
        when(outboxService.loadPendingBatch(50)).thenReturn(List.of(message));
        return message;
    }

    private void runPublisher() {
        new OrderOutboxPublisher(outboxService, rocketMQTemplate, JsonMapper.builder().build(), 50)
                .publishPending();
    }

    private static Stream<Arguments> unconfirmedResults() {
        return Stream.of(
                Arguments.of(null, "null"),
                Arguments.of(sendResult(null), "null"),
                Arguments.of(sendResult(SendStatus.FLUSH_DISK_TIMEOUT), "FLUSH_DISK_TIMEOUT"),
                Arguments.of(sendResult(SendStatus.FLUSH_SLAVE_TIMEOUT), "FLUSH_SLAVE_TIMEOUT"),
                Arguments.of(sendResult(SendStatus.SLAVE_NOT_AVAILABLE), "SLAVE_NOT_AVAILABLE"));
    }

    private static SendResult sendResult(SendStatus status) {
        SendResult result = new SendResult();
        result.setSendStatus(status);
        return result;
    }
}

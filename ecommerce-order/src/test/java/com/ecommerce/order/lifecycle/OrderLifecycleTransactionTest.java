package com.ecommerce.order.lifecycle;

import static com.ecommerce.common.constant.OrderStatus.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ecommerce.common.dto.CompensationRefundRequest;
import com.ecommerce.common.dto.CouponReleaseMessage;
import com.ecommerce.common.dto.OrderInventoryMessage;
import com.ecommerce.common.dto.OrderPaidMessage;
import com.ecommerce.common.dto.RecommendationSignal;
import com.ecommerce.common.dto.SeckillStockReleaseMessage;
import com.ecommerce.order.baseline.OrderMySqlFixture;
import com.ecommerce.order.consumer.StockReservedConsumer;
import com.ecommerce.order.entity.Order;

import com.ecommerce.order.mapper.OrderMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.aop.support.AopUtils;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.interceptor.TransactionAttributeSource;

import tools.jackson.databind.JsonNode;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;

@Execution(ExecutionMode.SAME_THREAD)
@ResourceLock("order-phase1-sandbox")
@EnabledIfEnvironmentVariable(named = "ORDER_PHASE1_MYSQL_PORT", matches = ".+")
class OrderLifecycleTransactionTest extends OrderMySqlFixture {
    private static final String ORDER_NO = "LIFECYCLE-ORDER";
    private static final LocalDateTime CREATED_AT = LocalDateTime.of(2025, 1, 2, 3, 4, 5);
    private static final LocalDateTime DEADLINE = CREATED_AT.plusMinutes(30);
    private static final String CANCEL_TOPIC = "order-cancelled";
    private static final String CAS = "OrderMapper.update";
    private static final String REFUND_TOPIC = CompensationRefundRequest.TOPIC;
    private static final String RECOMMEND_TOPIC = RecommendationSignal.TOPIC;

    @Test
    void lifecycleOwnsWriteTransactionsWhileEventPreReadStaysOutside() throws Exception {
        var lifecycle = context.getBean(OrderLifecycle.class);
        var expiry = context.getBean(OrderLifecycle.Expiry.class);
        var payment = context.getBean(OrderPaymentWrites.class);
        var events = context.getBean(OrderLifecycle.Events.class);
        assertThat(context.getBeansOfType(OrderLifecycle.class)).hasSize(1);
        assertThat(context.getBeansOfType(OrderLifecycle.Events.class)).hasSize(1);
        assertThat(lifecycle).isSameAs(expiry).isSameAs(payment);
        assertThat(AopUtils.isAopProxy(lifecycle)).isTrue();
        assertThat(AopUtils.isAopProxy(events)).isFalse();

        var attributes = context.getBean(TransactionAttributeSource.class);
        var target = AopUtils.getTargetClass(lifecycle);
        assertThat(
                        attributes.getTransactionAttribute(
                                OrderLifecycle.Expiry.class.getMethod("findDue", int.class),
                                target))
                .isNull();
        assertThat(
                        attributes
                                .getTransactionAttribute(
                                        OrderLifecycle.Expiry.class.getMethod("expire", Long.class),
                                        target)
                                .getPropagationBehavior())
                .isEqualTo(TransactionDefinition.PROPAGATION_REQUIRED);
        assertThat(
                        attributes
                                .getTransactionAttribute(
                                        OrderPaymentWrites.class.getMethod(
                                                "confirmPayment",
                                                Order.class,
                                                OrderPaidMessage.class),
                                        target)
                                .getPropagationBehavior())
                .isEqualTo(TransactionDefinition.PROPAGATION_REQUIRED);
        assertThat(
                        attributes
                                .getTransactionAttribute(
                                        OrderPaymentWrites.class.getMethod(
                                                "applyInventoryCompensation",
                                                OrderPaidMessage.class),
                                        target)
                                .getPropagationBehavior())
                .isEqualTo(TransactionDefinition.PROPAGATION_REQUIRED);
    }

    @ParameterizedTest
    @CsvSource({"-1,1,0", "0,4,1", "1,4,1"})
    void paidAtBeforeDeadlinePaysAndAtOrAfterDeadlineClosesAndCompensates(
            int seconds, int expectedStatus, int refundCount) {
        seedOrder(PENDING);
        paidConsumer.onMessage(new OrderPaidMessage(ORDER_NO, PAID, DEADLINE.plusSeconds(seconds)));

        assertThat(status(LONG_ID)).isEqualTo(expectedStatus);
        assertThat(countTopic(REFUND_TOPIC)).isEqualTo(refundCount);
        assertThat(countTopic(CANCEL_TOPIC)).isEqualTo(refundCount);
        assertThat(countTopic(RECOMMEND_TOPIC)).isEqualTo(1 - refundCount);
        assertThat(refundRequired()).isEqualTo(refundCount == 1);
        assertThat(updateCounts(CAS)).containsExactly(1);
    }

    @Test
    void paidConsumerPreReadsOutsideTransactionAndCommitsCasAndRecommendationTogether() {
        seedOrder(PENDING);
        item(LONG_ID, ORDER_NO, 102, 201, MERCHANT, true, LONG_ID + 102);
        hook.set(
                (sql, after) -> {
                    if (after && sql.startsWith("OutboxMapper.insert ")) {
                        assertThat(
                                        independentJdbc.queryForObject(
                                                "SELECT status FROM `order` WHERE id=?",
                                                Integer.class,
                                                LONG_ID))
                                .isEqualTo(PENDING);
                        assertThat(
                                        independentJdbc.queryForObject(
                                                "SELECT COUNT(*) FROM message_outbox",
                                                Integer.class))
                                .isZero();
                    }
                });
        try {
            paidConsumer.onMessage(payment());
        } finally {
            hook.remove();
        }
        var orderReads = links.stream().filter(s -> s.contains("OrderMapper.selectList")).toList();
        assertThat(orderReads).hasSize(2);
        assertThat(orderReads.getFirst())
                .contains("|false|", "order_no = ?")
                .doesNotEndWith("FOR UPDATE");
        assertThat(orderReads.getLast()).contains("|true|", "order_no = ?").endsWith("FOR UPDATE");
        String lockConnection = connection(orderReads.getLast());
        assertThat(connection(orderReads.getFirst())).isNotEqualTo(lockConnection);
        assertThat(links)
                .anyMatch(s -> s.contains("|true|" + lockConnection + "|OrderMapper.update "));
        assertThat(links)
                .anyMatch(s -> s.contains("|true|" + lockConnection + "|OutboxMapper.insert "));
        assertThat(status(LONG_ID)).isEqualTo(PAID);
        JsonNode recommendation = onlyEvent(RECOMMEND_TOPIC);
        assertThat(recommendation.get("eventId").asText()).isEqualTo(ORDER_NO);
        assertThat(recommendation.get("type").asText()).isEqualTo("PAID");
        assertThat(recommendation.get("userId").asText()).isEqualTo(Long.toString(BUYER));
        assertThat(recommendation.get("spuIds").toString()).isEqualTo("[\"201\"]");
        assertThat(recommendation.get("occurredAtMillis").asLong())
                .isEqualTo(payment().getPaidAt().toInstant(ZoneOffset.UTC).toEpochMilli());

        paidConsumer.onMessage(payment());
        assertThat(updateCounts(CAS)).containsExactly(1);
        assertThat(countTopic(RECOMMEND_TOPIC)).isEqualTo(1);
    }

    @Test
    void paidConsumerUsesThePreReadBuyerForRecommendationAndLocksByMessageNumber() {
        seedOrder(PENDING);
        seed(LONG_ID + 1, "OTHER-ORDER", SHIPPED, CREATED_AT);
        item(LONG_ID, ORDER_NO, 102, 201, MERCHANT, true, LONG_ID + 800);
        hook.set((sql, after) -> {
            if (after && sql.startsWith("OrderMapper.selectList ") && !sql.endsWith("FOR UPDATE")) {
                assertThat(independentJdbc.update(
                        "UPDATE `order` SET user_id=? WHERE id=?", 123L, LONG_ID)).isEqualTo(1);
            }
        });
        try {
            paidConsumer.onMessage(payment());
        } finally {
            hook.remove();
        }

        var reads = links.stream().filter(sql -> sql.contains("OrderMapper.selectList")).toList();
        assertThat(reads).hasSize(2);
        assertThat(reads.getFirst()).contains("|false|", "order_no = ?").doesNotEndWith("FOR UPDATE");
        assertThat(reads.getLast()).contains("|true|", "order_no = ?").endsWith("FOR UPDATE");
        assertThat(status(LONG_ID)).isEqualTo(PAID);
        assertThat(status(LONG_ID + 1)).isEqualTo(SHIPPED);
        assertThat(independentJdbc.queryForObject(
                "SELECT user_id FROM `order` WHERE id=?", Long.class, LONG_ID)).isEqualTo(123L);
        var event = onlyEvent(RECOMMEND_TOPIC);
        assertThat(event.get("eventId").asText()).isEqualTo(ORDER_NO);
        assertThat(event.get("userId").asText()).isEqualTo(Long.toString(BUYER));
        assertThat(event.get("spuIds").toString()).isEqualTo("[\"201\"]");
        assertThat(independentJdbc.queryForObject(
                "SELECT aggregate_id FROM message_outbox WHERE topic=?", String.class, RECOMMEND_TOPIC))
                .isEqualTo(ORDER_NO);
    }

    @ParameterizedTest
    @ValueSource(ints = {PAID, SHIPPED, COMPLETED, REFUNDED})
    void paidMessageForOtherStatesStopsAfterPreRead(int state) {
        seedOrder(state);
        paidConsumer.onMessage(payment());
        assertThat(links).hasSize(1);
        assertThat(links.getFirst()).contains("|false|").doesNotEndWith("FOR UPDATE");
        assertThat(status(LONG_ID)).isEqualTo(state);
        assertThat(count("message_outbox")).isZero();
    }

    @Test
    void missingOrderAndUnrecognisedStatusDoNotStartWriteTransaction() {
        paidConsumer.onMessage(payment());
        paidConsumer.onMessage(compensation());
        seedOrder(PENDING);
        paidConsumer.onMessage(new OrderPaidMessage(ORDER_NO, REFUNDED, DEADLINE));
        paidConsumer.onMessage(new OrderPaidMessage(ORDER_NO, null, DEADLINE));

        assertThat(links).hasSize(4).allMatch(s -> s.contains("|false|") && !isLock(s));
        assertThat(status(LONG_ID)).isEqualTo(PENDING);
        assertThat(count("message_outbox")).isZero();
    }

    @Test
    void nullCreationTimeIsNotExpiredAndNoItemsSuppressRecommendation() {
        seed(LONG_ID, ORDER_NO, PENDING, null);
        jdbc.update("DELETE FROM order_item WHERE order_id=?", LONG_ID);
        expiry.expire(LONG_ID);
        assertThat(status(LONG_ID)).isEqualTo(PENDING);
        paidConsumer.onMessage(new OrderPaidMessage(ORDER_NO, PAID, null));

        assertThat(status(LONG_ID)).isEqualTo(PAID);
        assertThat(updateCounts(CAS)).containsExactly(1);
        assertThat(count("message_outbox")).isZero();
    }

    @Test
    void nullOnlySpuProjectionPropagatesLegacyFailureAndRollsBackPaidCas() {
        seedOrder(PENDING);
        jdbc.update("UPDATE order_item SET spu_id=NULL WHERE order_id=?", LONG_ID);
        assertThatThrownBy(() -> paidConsumer.onMessage(payment()))
                .isInstanceOf(NullPointerException.class);
        assertThat(updateCounts(CAS)).containsExactly(1);
        assertThat(status(LONG_ID)).isEqualTo(PENDING);
        assertThat(count("message_outbox")).isZero();
    }

    @Test
    void latePaymentForCancelledOrderSetsRefundFlagOnceEvenWithRepeatDelivery() {
        seedOrder(CANCELLED);
        paidConsumer.onMessage(payment());
        paidConsumer.onMessage(payment());
        assertThat(refundRequired()).isTrue();
        assertThat(onlyEvent(REFUND_TOPIC).get("replay").asBoolean()).isFalse();
        assertThat(onlyEvent(REFUND_TOPIC).get("orderNo").asText()).isEqualTo(ORDER_NO);
        assertThat(countTopic(CANCEL_TOPIC)).isZero();
        assertThat(updateCounts("OrderMapper.markCompensationRefundRequired")).containsExactly(1);
        assertThat(updateCounts(CAS)).isEmpty();
    }

    @Test
    void paymentWriteReturnsFalseForLatePaymentAndCommitsCompensationOnly() {
        seedOrder(CANCELLED);
        var preRead = context.getBean(OrderMapper.class).selectById(LONG_ID);
        var writer = context.getBean(OrderPaymentWrites.class);

        assertThat(writer.confirmPayment(preRead, payment())).isFalse();

        assertThat(status(LONG_ID)).isEqualTo(CANCELLED);
        assertThat(refundRequired()).isTrue();
        assertThat(onlyEvent(REFUND_TOPIC).get("orderNo").asText()).isEqualTo(ORDER_NO);
        assertThat(onlyEvent(REFUND_TOPIC).get("replay").asBoolean()).isFalse();
        assertThat(countTopic(CANCEL_TOPIC)).isZero();
        assertThat(updateCounts("OrderMapper.markCompensationRefundRequired")).containsExactly(1);
        assertThat(updateCounts(CAS)).isEmpty();
        assertThat(links).anyMatch(sql -> sql.contains("|true|") && isLock(sql));
    }

    @ParameterizedTest
    @CsvSource({"0,false", "1,true"})
    void compensationCancelsOnlyPendingOrPaidAndDoesNotDuplicate(int original, boolean refund) {
        seedOrder(original);
        paidConsumer.onMessage(compensation());
        paidConsumer.onMessage(compensation());
        assertThat(status(LONG_ID)).isEqualTo(CANCELLED);
        assertThat(refundRequired()).isEqualTo(refund);
        assertThat(countTopic(REFUND_TOPIC)).isEqualTo(refund ? 1 : 0);
        assertCancellation();
        assertThat(updateCounts(CAS)).containsExactly(1);
    }

    @ParameterizedTest
    @ValueSource(ints = {SHIPPED, COMPLETED, CANCELLED, REFUNDED})
    void compensationKeepsOtherStatesAndDoesNotWriteEvents(int original) {
        seedOrder(original);
        paidConsumer.onMessage(compensation());
        assertThat(status(LONG_ID)).isEqualTo(original);
        assertThat(refundRequired()).isFalse();
        assertThat(count("message_outbox")).isZero();
        assertThat(updateCounts(CAS)).isEmpty();
    }

    @Test
    void compensatedPaidOrderWithExistingMarkerOnlyEmitsCancellation() {
        seedOrder(PAID);
        jdbc.update("UPDATE `order` SET payment_refund_required=TRUE WHERE id=?", LONG_ID);
        paidConsumer.onMessage(compensation());
        assertThat(status(LONG_ID)).isEqualTo(CANCELLED);
        assertThat(refundRequired()).isTrue();
        assertCancellation();
        assertThat(countTopic(REFUND_TOPIC)).isZero();
    }

    @Test
    void mqProductionFailurePropagatesAndRollsBackStateFlagAndEventsBeforeRedelivery() {
        seedOrder(PAID);
        assertInjectedRollback(() -> paidConsumer.onMessage(compensation()), 2);
        assertThat(status(LONG_ID)).isEqualTo(PAID);
        assertThat(refundRequired()).isFalse();
        assertThat(count("message_outbox")).isZero();
        paidConsumer.onMessage(compensation());
        assertThat(status(LONG_ID)).isEqualTo(CANCELLED);
        assertThat(refundRequired()).isTrue();
        assertThat(countTopic(CANCEL_TOPIC)).isEqualTo(1);
        assertThat(countTopic(REFUND_TOPIC)).isEqualTo(1);
    }

    @Test
    void buyerCancellationChecksExistenceOwnershipAndStateAndEmitsOriginalReleaseEvents() {
        checkFailure(() -> lifecycle.cancelByBuyer(BUYER, LONG_ID), 40010001);
        seedOrder(PENDING);
        jdbc.update(
                "UPDATE `order` SET user_coupon_id=901, seckill_item_id=71, points_reservation_no='P-LIFE' WHERE id=?",
                LONG_ID);
        checkFailure(() -> lifecycle.cancelByBuyer(BUYER + 1, LONG_ID), 40010007);
        lifecycle.cancelByBuyer(BUYER, LONG_ID);
        checkFailure(() -> lifecycle.cancelByBuyer(BUYER, LONG_ID), 40010002);
        assertThat(status(LONG_ID)).isEqualTo(CANCELLED);
        assertCancellation();
        assertThat(onlyEvent(CouponReleaseMessage.TOPIC).get("userCouponId").asText())
                .isEqualTo("901");
        assertThat(onlyEvent(SeckillStockReleaseMessage.TOPIC).get("itemId").asText())
                .isEqualTo("71");
        assertThat(count("message_outbox")).isEqualTo(3);
        assertThat(updateCounts(CAS)).containsExactly(1);
    }

    @ParameterizedTest
    @ValueSource(ints = {PAID, SHIPPED, COMPLETED, REFUNDED})
    void buyerCannotCancelANonPendingOrder(int state) {
        seedOrder(state);
        checkFailure(() -> lifecycle.cancelByBuyer(BUYER, LONG_ID), 40010002);
        assertThat(status(LONG_ID)).isEqualTo(state);
        assertThat(count("message_outbox")).isZero();
    }

    @Test
    void platformSameStateIsNoOpAndOnlyPendingToCancelledIsAllowed() {
        checkFailure(() -> lifecycle.updateFromAdmin(LONG_ID, CANCELLED, "super_admin", null), 40010001);
        seedOrder(PENDING);
        lifecycle.updateFromAdmin(LONG_ID, PENDING, "super_admin", null);
        checkFailure(() -> lifecycle.updateFromAdmin(LONG_ID, PAID, "super_admin", null), 40010007);
        checkFailure(() -> lifecycle.updateFromAdmin(LONG_ID, null, "super_admin", null), 40010007);
        assertThat(count("message_outbox")).isZero();
        lifecycle.updateFromAdmin(LONG_ID, CANCELLED, "super_admin", null);
        lifecycle.updateFromAdmin(LONG_ID, CANCELLED, "super_admin", null);
        assertCancellation();
        assertThat(updateCounts(CAS)).containsExactly(1);
    }

    @Test
    void merchantMustOwnWholeOrderEvenForSameStatus() {
        seedOrder(PENDING);
        item(LONG_ID, ORDER_NO, 102, 201, 88L, true, LONG_ID + 102);
        checkFailure(() -> lifecycle.updateFromAdmin(LONG_ID, PENDING, "merchant", MERCHANT), 40010007);
        checkFailure(() -> lifecycle.updateFromAdmin(LONG_ID, CANCELLED, "merchant", MERCHANT), 40010007);
        assertThat(count("message_outbox")).isZero();

        jdbc.update("DELETE FROM order_item WHERE id=?", LONG_ID + 102);
        lifecycle.updateFromAdmin(LONG_ID, CANCELLED, "merchant", MERCHANT);
        assertThat(status(LONG_ID)).isEqualTo(CANCELLED);
        assertCancellation();
    }

    @Test
    void expiryCutoffFilterSortAndLimitFollowExistingSql() {
        LocalDateTime recent = LocalDateTime.now().minusMinutes(10);
        seed(12, "SECOND-OLD", PENDING, CREATED_AT);
        seed(11, "FIRST-OLD", PENDING, CREATED_AT);
        seed(10, "LATER-OLD", PENDING, CREATED_AT.plusSeconds(10));
        seed(13, "RECENT", PENDING, recent);
        seed(14, "EMPTY-CREATED", PENDING, null);
        seed(15, "PAID-OLD", PAID, CREATED_AT);
        seed(16, "DELETED-OLD", PENDING, CREATED_AT);
        jdbc.update("UPDATE `order` SET deleted=1 WHERE id=16");

        assertThat(expiry.findDue(2)).containsExactly(11L, 12L);
        assertThat(expiry.findDue(200)).containsExactly(11L, 12L, 10L);
        assertThat(links)
                .allMatch(
                        s ->
                                s.contains("|false|")
                                        && s.contains(
                                                "created_at <= ? ORDER BY created_at, id LIMIT ?"));
    }

    @Test
    void expiryJobRollsBackFailedItemThenCommitsNextAndRepeatDoesNotRepublish() {
        seed(21, "FIRST-DUE", PENDING, CREATED_AT);
        seed(22, "SECOND-DUE", PENDING, CREATED_AT);
        var failures = new java.util.concurrent.atomic.AtomicBoolean();
        hook.set(
                (sql, after) -> {
                    if (after
                            && sql.startsWith("OutboxMapper.insert ")
                            && failures.compareAndSet(false, true)) {
                        throw new IllegalStateException("expiry fixture failure");
                    }
                });
        try {
            job.closeExpiredOrders();
        } finally {
            hook.remove();
        }
        assertThat(status(21)).isEqualTo(PENDING);
        assertThat(status(22)).isEqualTo(CANCELLED);
        assertThat(onlyEvent(CANCEL_TOPIC).get("orderNo").asText()).isEqualTo("SECOND-DUE");
        assertThat(links)
                .anyMatch(
                        s -> s.contains("|false|") && s.contains("OrderMapper.findExpiredPending"));
        var cancels = links.stream().filter(s -> s.contains("OutboxMapper.insert ")).toList();
        assertThat(cancels).hasSize(2).allMatch(s -> s.contains("|true|"));
        assertThat(connection(cancels.getFirst())).isNotEqualTo(connection(cancels.getLast()));
        job.closeExpiredOrders();
        job.closeExpiredOrders();
        assertThat(status(21)).isEqualTo(CANCELLED);
        assertThat(countTopic(CANCEL_TOPIC)).isEqualTo(2);
    }

    @Test
    void reservedMqUsesOneAutocommitUpdateForPendingPaidDuplicateCancelledAndMissing() {
        seedOrder(PENDING);
        seed(31, "PAID-RESERVE", PAID, CREATED_AT);
        seed(32, "CANCELLED-RESERVE", CANCELLED, CREATED_AT);
        seed(33, "SHIPPED-RESERVE", SHIPPED, CREATED_AT);
        seed(34, "DELETED-RESERVE", PENDING, CREATED_AT);
        jdbc.update("UPDATE `order` SET inventory_reserved=FALSE");
        jdbc.update("UPDATE `order` SET deleted=1 WHERE id=34");

        var stock = context.getBean(StockReservedConsumer.class);
        for (String no :
                List.of(
                        ORDER_NO,
                        ORDER_NO,
                        "PAID-RESERVE",
                        "CANCELLED-RESERVE",
                        "SHIPPED-RESERVE",
                        "DELETED-RESERVE",
                        "ABSENT")) {
            stock.onMessage(new OrderInventoryMessage(no, List.of()));
        }
        assertThat(links)
                .hasSize(7)
                .allMatch(
                        s ->
                                s.contains("|false|")
                                        && s.contains("markInventoryReserved UPDATE")
                                        && s.contains("status IN (0, 1) AND deleted = 0"));
        assertThat(updateCounts("OrderMapper.markInventoryReserved"))
                .containsExactly(1, 1, 1, 0, 0, 0, 0);
        assertThat(
                        independentJdbc.queryForList(
                                "SELECT order_no FROM `order` WHERE inventory_reserved=TRUE",
                                String.class))
                .containsExactlyInAnyOrder(ORDER_NO, "PAID-RESERVE");
        assertThat(count("message_outbox")).isZero();
    }

    @Test
    void manualRefundRetryRequiresCancelledAndFlagAndKeepsReplayOnEveryInvocation() {
        checkFailure(() -> lifecycle.retryCompensationRefund(LONG_ID), 40010001);
        seedOrder(PAID);
        jdbc.update("UPDATE `order` SET payment_refund_required=TRUE WHERE id=?", LONG_ID);
        checkFailure(() -> lifecycle.retryCompensationRefund(LONG_ID), 40010019);
        jdbc.update(
                "UPDATE `order` SET status=4, payment_refund_required=FALSE WHERE id=?", LONG_ID);
        checkFailure(() -> lifecycle.retryCompensationRefund(LONG_ID), 40010019);
        jdbc.update("UPDATE `order` SET payment_refund_required=TRUE WHERE id=?", LONG_ID);
        assertInjectedRollback(() -> lifecycle.retryCompensationRefund(LONG_ID), 1);
        assertThat(countTopic(REFUND_TOPIC)).isZero();
        lifecycle.retryCompensationRefund(LONG_ID);
        lifecycle.retryCompensationRefund(LONG_ID);

        assertThat(status(LONG_ID)).isEqualTo(CANCELLED);
        assertThat(refundRequired()).isTrue();
        assertThat(events(REFUND_TOPIC))
                .hasSize(2)
                .allSatisfy(
                        event -> {
                            assertThat(event.get("orderNo").asText()).isEqualTo(ORDER_NO);
                            assertThat(event.get("replay").asBoolean()).isTrue();
                            assertThat(event.get("reason").asText()).isEqualTo("管理员重试订单补偿退款");
                        });
        assertThat(links).anyMatch(s -> s.contains("|true|") && s.contains("id = ?") && isLock(s));
    }

    @Test
    void concurrentDuplicatePaidMessagesPublishOneRecommendation() throws Exception {
        seedOrder(PENDING);
        var race =
                race(
                        () -> paidConsumer.onMessage(payment()),
                        OrderLifecycleTransactionTest::isCas,
                        () -> paidConsumer.onMessage(payment()),
                        OrderLifecycleTransactionTest::isLock);
        assertRace(race);
        assertThat(status(LONG_ID)).isEqualTo(PAID);
        assertThat(updateCounts(CAS)).containsExactly(1);
        assertThat(countTopic(RECOMMEND_TOPIC)).isEqualTo(1);
        assertThat(countTopic(REFUND_TOPIC)).isZero();
    }

    @Test
    void concurrentDuplicateCompensationPublishesOneCancellationAndOneRefund() throws Exception {
        seedOrder(PAID);
        var race =
                race(
                        () -> paidConsumer.onMessage(compensation()),
                        OrderLifecycleTransactionTest::isCas,
                        () -> paidConsumer.onMessage(compensation()),
                        OrderLifecycleTransactionTest::isLock);
        assertRace(race);
        assertThat(status(LONG_ID)).isEqualTo(CANCELLED);
        assertThat(refundRequired()).isTrue();
        assertThat(updateCounts(CAS)).containsExactly(1);
        assertCancellation();
        assertThat(onlyEvent(REFUND_TOPIC).get("replay").asBoolean()).isFalse();
    }

    @Test
    void administratorCancellationWinningAgainstPaymentCreatesOneCompensation() throws Exception {
        seedOrder(PENDING);
        var race =
                race(
                        () -> lifecycle.updateFromAdmin(LONG_ID, CANCELLED, "super_admin", null),
                        OrderLifecycleTransactionTest::isCas,
                        () -> paidConsumer.onMessage(payment()),
                        OrderLifecycleTransactionTest::isLock);
        assertRace(race);
        assertThat(status(LONG_ID)).isEqualTo(CANCELLED);
        assertThat(refundRequired()).isTrue();
        assertThat(updateCounts(CAS)).containsExactly(1);
        assertCancellation();
        assertThat(countTopic(RECOMMEND_TOPIC)).isZero();
        assertThat(countTopic(REFUND_TOPIC)).isEqualTo(1);
    }

    @Test
    void buyerCancellationWinningAgainstExpiryMakesLosingCasAZeroRowNoOp() throws Exception {
        seedOrder(PENDING);
        var race =
                race(
                        () -> lifecycle.cancelByBuyer(BUYER, LONG_ID),
                        OrderLifecycleTransactionTest::isCas,
                        () -> expiry.expire(LONG_ID),
                        OrderLifecycleTransactionTest::isCas);
        assertRace(race);
        assertThat(status(LONG_ID)).isEqualTo(CANCELLED);
        assertThat(updateCounts(CAS)).containsExactly(1, 0);
        assertThat(refundRequired()).isFalse();
        assertCancellation();
        assertThat(count("message_outbox")).isEqualTo(1);
    }

    private void assertRace(Race race) {
        assertThat(race.winner()).isNull();
        assertThat(race.loser()).isNull();
        assertThat(
                        links.stream()
                                .filter(s -> s.startsWith("race-") && s.contains("|true|"))
                                .map(OrderLifecycleTransactionTest::connection)
                                .distinct()
                                .toList())
                .hasSize(2);
    }

    private void assertInjectedRollback(Runnable operation, int outboxInsert) {
        var writes = new java.util.concurrent.atomic.AtomicInteger();
        hook.set(
                (sql, after) -> {
                    if (after
                            && sql.startsWith("OutboxMapper.insert ")
                            && writes.incrementAndGet() == outboxInsert) {
                        throw new IllegalStateException("lifecycle fixture rollback");
                    }
                });
        try {
            assertThatThrownBy(operation::run)
                    .hasStackTraceContaining("lifecycle fixture rollback");
        } finally {
            hook.remove();
        }
        assertThat(writes).hasValue(outboxInsert);
    }

    private boolean refundRequired() {
        return jdbc.queryForObject(
                "SELECT payment_refund_required FROM `order` WHERE id=?", Boolean.class, LONG_ID);
    }

    private void assertCancellation() {
        var event = onlyEvent(CANCEL_TOPIC);
        assertThat(event.get("orderNo").asText()).isEqualTo(ORDER_NO);
        assertThat(event.get("items").get(0).get("skuId").asText()).isEqualTo("101");
        assertThat(event.get("items").get(0).get("quantity").asInt()).isEqualTo(2);
    }

    private List<JsonNode> events(String topic) {
        return jdbc.query(
                "SELECT payload_json FROM message_outbox WHERE topic=? ORDER BY id",
                (rs, index) -> json.readTree(rs.getString(1)),
                topic);
    }

    private JsonNode onlyEvent(String topic) {
        var messages = events(topic);
        assertThat(messages).hasSize(1);
        return messages.getFirst();
    }

    private void seedOrder(int state) {
        seed(LONG_ID, ORDER_NO, state, CREATED_AT);
    }

    private static OrderPaidMessage payment() {
        return new OrderPaidMessage(ORDER_NO, PAID, DEADLINE.minusSeconds(1));
    }

    private static OrderPaidMessage compensation() {
        return new OrderPaidMessage(ORDER_NO, CANCELLED, null);
    }

    private static boolean isCas(String sql) {
        return sql.startsWith(CAS + " ");
    }

    private static boolean isLock(String sql) {
        return sql.endsWith("FOR UPDATE");
    }

    private static String connection(String link) {
        return link.split("\\|", 4)[2];
    }

    private static final tools.jackson.databind.json.JsonMapper json =
            tools.jackson.databind.json.JsonMapper.builder().build();
}

package com.ecommerce.order.aftersale;

import static com.ecommerce.common.constant.OrderStatus.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ecommerce.common.dto.AfterSaleRefundRequest;
import com.ecommerce.common.dto.ManualRefundCommand;
import com.ecommerce.common.dto.OrderRefundedMessage;
import com.ecommerce.common.outbox.OutboxService;
import com.ecommerce.common.result.BusinessException;
import com.ecommerce.order.aftersale.interop.RefundShippingInterlock;
import com.ecommerce.order.baseline.OrderMySqlFixture;
import com.ecommerce.order.consumer.AfterSaleRefundedConsumer;
import com.ecommerce.order.entity.AfterSale;
import com.ecommerce.order.fulfillment.OrderFulfillment;
import com.ecommerce.order.fulfillment.evidence.ClaimCleanup;
import com.ecommerce.order.fulfillment.evidence.ShippingEvidence;
import com.ecommerce.order.service.AfterSaleService;
import com.ecommerce.order.service.OrderFulfillmentService;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.aop.support.AopUtils;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.interceptor.TransactionAttributeSource;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

@Execution(ExecutionMode.SAME_THREAD)
@ResourceLock("order-phase1-sandbox")
@EnabledIfEnvironmentVariable(named = "ORDER_PHASE1_MYSQL_PORT", matches = ".+")
class OrderAfterSalesTransactionTest extends OrderMySqlFixture {
    private static final String NO = "AFTER-SALE-ORDER";
    private static final String REFUND = AfterSaleRefundRequest.TOPIC;
    private static final String RELEASE = "after-sale-stock-release";
    private static final String REJECTED = "manual-refund-rejected";
    private static final LocalDateTime CREATED = LocalDateTime.of(2025, 2, 10, 0, 0);
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Test
    void saleAndClaimOwnersProvideUniqueProxiesAndKeepOriginalTransactionBoundaries() throws Exception {
        var afterSales = context.getBean(AfterSaleService.class);
        assertThat(context.getBeansOfType(OrderAfterSales.class)).hasSize(1);
        assertThat(context.getBeansOfType(OrderAfterSales.Manual.class)).hasSize(1);
        assertThat(context.getBeansOfType(OrderAfterSales.Outcomes.class)).hasSize(1);
        assertThat(sales())
                .isSameAs(afterSales)
                .isSameAs(manuals())
                .isSameAs(context.getBean(OrderAfterSales.Outcomes.class));
        assertThat(AopUtils.isAopProxy(afterSales)).isTrue();
        assertThat(AopUtils.isAopProxy(context.getBean(OrderFulfillmentService.class))).isTrue();
        assertThat(context.getBeansOfType(OrderFulfillment.Events.class)).hasSize(1);
        assertThat(context.getBeansOfType(OrderFulfillment.Claims.class)).hasSize(1);
        assertThat(context.getBeansOfType(ClaimCleanup.class)).hasSize(1);
        var evidence = context.getBean(ShippingEvidence.class);
        var claims = context.getBean(OrderFulfillment.Claims.class);
        assertThat(context.getBean(ClaimCleanup.class)).isSameAs(evidence);
        assertThat(AopUtils.isAopProxy(evidence)).isFalse();
        assertThat(AopUtils.isAopProxy(context.getBean(RefundShippingInterlock.class))).isFalse();
        assertThat(AopUtils.isAopProxy(context.getBean(OrderFulfillment.Events.class))).isFalse();
        assertThat(AopUtils.isAopProxy(claims)).isTrue();

        var attributes = context.getBean(TransactionAttributeSource.class);
        assertThat(
                        attributes.getTransactionAttribute(
                                OrderAfterSales.class.getMethod(
                                        "buyerStatus", Long.class, String.class),
                                AfterSaleService.class))
                .isNull();
        assertThat(
                        attributes
                                .getTransactionAttribute(
                                        OrderAfterSales.class.getMethod(
                                                "review",
                                                Long.class,
                                                Long.class,
                                                boolean.class,
                                                String.class),
                                        AfterSaleService.class)
                                .getPropagationBehavior())
                .isEqualTo(TransactionDefinition.PROPAGATION_REQUIRED);
        assertThat(
                        attributes
                                .getTransactionAttribute(
                                        OrderFulfillment.Claims.class.getMethod(
                                                "claim",
                                                Long.class,
                                                String.class,
                                                Long.class,
                                                boolean.class),
                                        AopUtils.getTargetClass(claims))
                                .getPropagationBehavior())
                .isEqualTo(TransactionDefinition.PROPAGATION_REQUIRED);
        for (var method : OrderFulfillment.Claims.class.getMethods()) {
            if (!method.getName().equals("claim")) {
                assertThat(attributes.getTransactionAttribute(method, AopUtils.getTargetClass(claims)))
                        .as(method.getName())
                        .isNull();
            }
        }
        assertThat(
                        attributes
                                .getTransactionAttribute(
                                        OrderFulfillmentService.class.getMethod(
                                                "advance",
                                                Long.class,
                                                boolean.class,
                                                boolean.class),
                                        OrderFulfillmentService.class)
                                .getPropagationBehavior())
                .isEqualTo(TransactionDefinition.PROPAGATION_REQUIRED);
    }

    @Test
    void buyerApplicationUsesRemainingAmountAndKeepsFirstApplication() {
        checkFailure(() -> sales().apply(BUYER, NO, "missing"), 40010001);
        seedOrder(PAID);
        jdbc.update("UPDATE `order` SET refunded_amount=7.25 WHERE id=?", LONG_ID);
        checkFailure(() -> sales().apply(BUYER + 1, NO, "wrong user"), 40010001);

        var first = sales().apply(BUYER, NO, " first ");
        var again = sales().apply(BUYER, NO, "changed");
        assertThat(first.getId()).isEqualTo(again.getId());
        assertThat(again.getReason()).isEqualTo("first");
        assertThat(again.getAmount()).isEqualByComparingTo("12.75");
        assertThat(again.getMerchantId()).isEqualTo(MERCHANT);
        assertThat(sales().buyerStatus(BUYER, NO).canApply()).isFalse();
        assertThat(count("order_after_sale")).isEqualTo(1);
        assertThat(count("message_outbox")).isZero();
        assertThatThrownBy(
                        () ->
                                independentJdbc.update(
                                        """
                INSERT INTO order_after_sale (id, order_id, order_no, user_id, amount, reason, status)
                VALUES (12345, ?, ?, ?, 2, 'duplicate fixture', 'PENDING')
                """,
                                        LONG_ID,
                                        NO,
                                        BUYER))
                .isInstanceOf(DuplicateKeyException.class);
        assertThat(count("order_after_sale")).isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(ints = {PENDING, SHIPPED, COMPLETED, CANCELLED, REFUNDED})
    void orderOutsidePaidStateRejectsNewBuyerApplication(int status) {
        seedOrder(status);
        assertThat(sales().buyerStatus(BUYER, NO).canApply()).isFalse();
        checkFailure(() -> sales().apply(BUYER, NO, "state"), 40010010);
        assertThat(count("order_after_sale")).isZero();
    }

    @Test
    void legacySkuCanResolveMerchantWhileRecordedPlatformOwnershipStaysNull() {
        seedOrder(PAID);
        jdbc.update(
                "UPDATE order_item SET merchant_id=NULL, merchant_scope_recorded=FALSE WHERE order_id=?",
                LONG_ID);
        assertThat(sales().apply(BUYER, NO, "legacy").getMerchantId()).isEqualTo(MERCHANT);

        seed(LONG_ID + 1, "PLATFORM", PAID, CREATED);
        jdbc.update("UPDATE order_item SET merchant_id=NULL WHERE order_id=?", LONG_ID + 1);
        assertThat(sales().apply(BUYER, "PLATFORM", "platform").getMerchantId()).isNull();
    }

    @Test
    void duplicateApplicationsCompeteOnOrderLockAndReturnSameCase() throws Exception {
        seedOrder(PAID);
        var first = new AtomicReference<AfterSale>();
        var second = new AtomicReference<AfterSale>();
        var race =
                race(
                        () -> first.set(sales().apply(BUYER, NO, "first")),
                        sql -> sql.startsWith("AfterSaleMapper.insert "),
                        () -> second.set(sales().apply(BUYER, NO, "second")),
                        OrderAfterSalesTransactionTest::orderLock);
        assertThat(race.winner()).isNull();
        assertThat(race.loser()).isNull();
        assertThat(second.get().getId()).isEqualTo(first.get().getId());
        assertThat(second.get().getReason()).isEqualTo("first");
        assertThat(updateCounts("AfterSaleMapper.insert")).containsExactly(1);
        assertThat(count("order_after_sale")).isEqualTo(1);
        assertThat(count("message_outbox")).isZero();
        assertDistinctTransactionConnections();
    }

    @Test
    void reviewRejectionRequiresNoteAndIsNeitherRepeatableNorVisibleToAnotherMerchant() {
        var id = pending();
        checkFailure(() -> sales().review(MERCHANT + 1, id, true, null), 40010009);
        checkFailure(() -> sales().review(MERCHANT, id, false, " "), 40010012);
        var rejected = sales().review(MERCHANT, id, false, " rejected ");
        assertThat(rejected.getStatus()).isEqualTo(AfterSale.Status.REJECTED);
        assertThat(rejected.getReviewNote()).isEqualTo("rejected");
        assertThat(caseState()).isEqualTo("REJECTED");
        checkFailure(() -> sales().review(null, id, true, null), 40010011);
        assertThat(updateCounts("AfterSaleMapper.updateById")).containsExactly(1);
        assertThat(count("message_outbox")).isZero();
    }

    @Test
    void concurrentApprovalIsSerializedByCaseLockAndWritesOneRefundRequest() throws Exception {
        var id = pending();
        links.clear();
        var race =
                race(
                        () -> sales().review(null, id, true, "approved"),
                        sql -> sql.startsWith("AfterSaleMapper.updateById "),
                        () -> sales().review(MERCHANT, id, true, "repeat"),
                        OrderAfterSalesTransactionTest::caseLock);
        assertThat(race.winner()).isNull();
        assertThat(race.loser())
                .hasMessage("售后申请已处理，请刷新")
                .isInstanceOfSatisfying(
                        BusinessException.class,
                        failure ->
                                assertThat(failure.getErrorCode().getCode()).isEqualTo(40010011));
        assertThat(caseState()).isEqualTo("REFUNDING");
        assertThat(caseValue("refund_attempt", Integer.class)).isEqualTo(1);
        assertThat(event(REFUND).get("afterSaleId").asLong()).isEqualTo(id);
        assertThat(event(REFUND).get("refundAttempt").asInt()).isEqualTo(1);
        assertThat(updateCounts("AfterSaleMapper.updateById")).containsExactly(1);
        assertThat(links.stream().filter(OrderAfterSalesTransactionTest::lock).toList())
                .hasSize(2)
                .allMatch(OrderAfterSalesTransactionTest::caseLock);
        assertDistinctTransactionConnections();
    }

    @Test
    void reviewAndRetryRollBackTheirCaseUpdateWhenOutboxFails() {
        var id = pending();
        failAfterOutbox(() -> sales().review(null, id, true, "approved"));
        assertThat(caseState()).isEqualTo("PENDING");
        assertThat(caseValue("review_note", String.class)).isNull();
        assertThat(caseValue("refund_attempt", Integer.class)).isZero();
        assertThat(countTopic(REFUND)).isZero();

        sales().review(null, id, true, null);
        deliver(result(NO, id, 1, "FAILED", null, null));
        assertThat(caseState()).isEqualTo("FAILED");
        assertThat(caseValue("failure_reason", String.class)).isEqualTo("fixture refusal");
        links.clear();
        failAfterOutbox(() -> sales().retryRefund(id));
        assertOrderThenCaseLock();
        assertThat(caseState()).isEqualTo("FAILED");
        assertThat(caseValue("refund_attempt", Integer.class)).isEqualTo(1);
        assertThat(countTopic(REFUND)).isEqualTo(1);
    }

    @Test
    void retryRecalculatesPaidBalanceAndIgnoresPriorFailureButAcceptsLateMatchingSuccess() {
        var id = pending();
        sales().review(null, id, true, null);
        deliver(result(NO, id, 1, "FAILED", null, null));
        jdbc.update("UPDATE `order` SET refunded_amount=4.00 WHERE id=?", LONG_ID);
        links.clear();

        var retry = sales().retryRefund(id);
        assertOrderThenCaseLock();
        assertThat(retry.getAmount()).isEqualByComparingTo("16.00");
        assertThat(retry.getRefundAttempt()).isEqualTo(2);
        assertThat(retry.getRefundNo()).isNull();
        assertThat(caseValue("failure_reason", String.class)).isNull();
        checkFailure(() -> sales().retryRefund(id), 40010015);
        assertThat(countTopic(REFUND)).isEqualTo(2);
        deliver(result(NO, id, 1, "FAILED", null, null));
        assertThat(caseState()).isEqualTo("REFUNDING");
        var late = result(NO, id, 1, "SUCCESS", "OLD-REFUND", new BigDecimal("16.00"));
        late.setCumulativeRefundAmount(new BigDecimal("20.00"));
        deliver(late);
        assertThat(caseState()).isEqualTo("REFUNDED");
        assertThat(caseValue("refund_no", String.class)).isEqualTo("OLD-REFUND");
        assertThat(status(LONG_ID)).isEqualTo(REFUNDED);
        assertThat(countTopic(RELEASE)).isEqualTo(1);
    }

    @Test
    void manualRejectsPersistThroughBusinessExceptionAndAreNeverPublisherCandidates() {
        seedOrder(PAID);
        var command = new ManualRefundCommand("reject", "too much", new BigDecimal("20.01"), false);
        checkFailure(() -> manuals().requestManualRefund(NO, command), 40010023);
        checkFailure(() -> manuals().requestManualRefund(NO, command), 40010023);

        assertThat(
                        independentJdbc.queryForObject(
                                "SELECT status FROM message_outbox WHERE topic=? AND aggregate_id=?",
                                Integer.class,
                                REJECTED,
                                NO + ":reject"))
                .isEqualTo(2);
        assertThat(
                        independentJdbc.queryForObject(
                                "SELECT COUNT(*) FROM message_outbox WHERE topic=?",
                                Integer.class,
                                REJECTED))
                .isEqualTo(1);
        assertThat(
                        independentJdbc.queryForObject(
                                "SELECT manual_refund_key FROM `order` WHERE id=?",
                                String.class,
                                LONG_ID))
                .isNull();
        assertThat(manuals().manualRefundState(NO, "reject")).isEqualTo("REJECTED");
        assertThat(context.getBean(OutboxService.class).loadPendingBatch(10)).isEmpty();
        assertThat(links).anyMatch(s -> s.contains("|true|") && s.contains("OutboxMapper.insert"));
    }

    @Test
    void manualPendingFullCaptureWithSameBusinessKeyIsIdempotent() {
        seedOrder(PENDING);
        var request =
                new ManualRefundCommand(
                        "capture", "capture arrived first", new BigDecimal("20"), false);
        checkFailure(
                () ->
                        manuals()
                                .requestManualRefund(
                                        NO,
                                        new ManualRefundCommand(
                                                "partial",
                                                "partial on pending",
                                                new BigDecimal("10"),
                                                false)),
                40010023);
        manuals().requestManualRefund(NO, request);
        manuals().requestManualRefund(NO, request);
        checkFailure(
                () ->
                        manuals()
                                .requestManualRefund(
                                        NO,
                                        new ManualRefundCommand("other", "another", null, false)),
                40010024);

        assertThat(caseValueFromOrder("manual_refund_key", String.class))
                .isEqualTo(NO + ":capture");
        assertThat(manuals().manualRefundState(NO, "capture")).isEqualTo("PENDING");
        assertThat(countTopic(REFUND)).isEqualTo(1);
        assertThat(event(REFUND).get("manualRefundKey").asText()).isEqualTo(NO + ":capture");
    }

    @Test
    void openCaseBlocksManualRefundWithoutCreatingARejectionRecord() {
        pending();
        links.clear();
        checkFailure(
                () ->
                        manuals()
                                .requestManualRefund(
                                        NO,
                                        new ManualRefundCommand(
                                                "case-block", "blocked", null, false)),
                40010024);
        assertThat(manuals().manualRefundState(NO, "case-block")).isEqualTo("UNKNOWN");
        assertThat(count("message_outbox")).isZero();
        assertThat(caseValueFromOrder("manual_refund_key", String.class)).isNull();
        assertOrderThenCaseLock();
    }

    @Test
    void occupiedOrderRejectsManualBeforeShipmentAndShippedManualCanFinishWithoutStockRelease() {
        seedOrder(PAID);
        jdbc.update(
                "INSERT INTO order_shipping_claim(order_id, shipping_no, managed, expires_at) VALUES (?, 'active', FALSE, NULL)",
                LONG_ID);
        checkFailure(
                () ->
                        manuals()
                                .requestManualRefund(
                                        NO, new ManualRefundCommand("occupied", "no", null, false)),
                40010023);
        jdbc.update("UPDATE `order` SET status=? WHERE id=?", SHIPPED, LONG_ID);
        manuals().requestManualRefund(NO, new ManualRefundCommand("after", "yes", null, true));
        var outcome = result(NO, null, 0, "SUCCESS", "SHIPPED-REFUND", new BigDecimal("20"));
        outcome.setManualRefundKey(NO + ":after");
        deliver(outcome);

        assertThat(status(LONG_ID)).isEqualTo(REFUNDED);
        assertThat(caseValueFromOrder("manual_refund_key", String.class)).isNull();
        assertThat(countTopic(REFUND)).isEqualTo(1);
        assertThat(countTopic(REJECTED)).isEqualTo(1);
        assertThat(countTopic(RELEASE)).isZero();
    }

    @Test
    void concurrentRefundSuccessLocksOrderThenCaseAndReleasesStockOnce() throws Exception {
        var id = pending();
        sales().review(null, id, true, null);
        var result = result(NO, id, 1, "SUCCESS", "REFUND-OK", new BigDecimal("20"));
        links.clear();
        var race =
                race(
                        () -> deliver(result),
                        sql -> sql.startsWith("OrderMapper.update "),
                        () -> deliver(result),
                        OrderAfterSalesTransactionTest::orderLock);
        assertThat(race.winner()).isNull();
        assertThat(race.loser()).isNull();
        assertThat(caseState()).isEqualTo("REFUNDED");
        assertThat(caseValue("refund_no", String.class)).isEqualTo("REFUND-OK");
        assertThat(status(LONG_ID)).isEqualTo(REFUNDED);
        assertThat(updateCounts("OrderMapper.update")).containsExactly(1);
        assertThat(event(RELEASE).get("items").get(0).get("skuId").asLong()).isEqualTo(101);
        assertThat(event(RELEASE).get("items").get(0).get("quantity").asInt()).isEqualTo(2);
        assertDistinctTransactionConnections();
        for (String thread : List.of("race-winner", "race-loser")) {
            var locks =
                    links.stream()
                            .filter(s -> s.startsWith(thread + "|true|"))
                            .filter(OrderAfterSalesTransactionTest::lock)
                            .toList();
            assertThat(locks).hasSize(2);
            assertThat(orderLock(locks.get(0))).isTrue();
            assertThat(caseLock(locks.get(1))).isTrue();
            assertThat(connection(locks.get(0))).isEqualTo(connection(locks.get(1)));
        }
    }

    @Test
    void refundReleaseFailureRollsBackOrderAmountAndCaseWithoutAcknowledgingResult() {
        var id = pending();
        sales().review(null, id, true, null);
        links.clear();
        var outcome = result(NO, id, 1, "SUCCESS", "ROLLBACK", new BigDecimal("20"));
        failAfterOutbox(() -> deliver(outcome));
        assertOrderThenCaseLock();
        assertThat(status(LONG_ID)).isEqualTo(PAID);
        assertThat(caseState()).isEqualTo("REFUNDING");
        assertThat(caseValue("refund_no", String.class)).isNull();
        assertThat(caseValueFromOrder("refunded_amount", BigDecimal.class))
                .isEqualByComparingTo("0");
        assertThat(countTopic(RELEASE)).isZero();
        deliver(outcome);
        assertThat(countTopic(RELEASE)).isEqualTo(1);
    }

    @Test
    void missingCaseIsIgnoredAndMatchingCaseCanRecordSuccessWhenOrderDisappears() {
        var id = pending();
        sales().review(null, id, true, null);
        deliver(result(NO, id + 1, 1, "SUCCESS", "BAD-CASE", new BigDecimal("20")));
        assertThat(caseState()).isEqualTo("REFUNDING");
        assertThat(status(LONG_ID)).isEqualTo(PAID);

        jdbc.update("UPDATE `order` SET deleted=1 WHERE id=?", LONG_ID);
        deliver(result(NO, id, 2, "SUCCESS", "BAD-ATTEMPT", new BigDecimal("20")));
        assertThat(caseState()).isEqualTo("REFUNDING");
        deliver(result(NO, id, 1, "SUCCESS", "MISSING-ORDER", new BigDecimal("20")));
        assertThat(caseState()).isEqualTo("REFUNDED");
        assertThat(caseValue("refund_no", String.class)).isEqualTo("MISSING-ORDER");
        assertThat(caseValue("failure_reason", String.class)).contains("订单不存在");
        assertThat(countTopic(RELEASE)).isZero();
    }

    private void failAfterOutbox(Runnable operation) {
        hook.set(
                (sql, after) -> {
                    if (after && sql.startsWith("OutboxMapper.insert ")) {
                        throw new IllegalStateException("phase3b fixture Outbox rollback");
                    }
                });
        try {
            assertThatThrownBy(operation::run)
                    .hasStackTraceContaining("phase3b fixture Outbox rollback");
        } finally {
            hook.remove();
        }
    }

    private void assertOrderThenCaseLock() {
        var locks = links.stream().filter(OrderAfterSalesTransactionTest::lock).toList();
        assertThat(locks).hasSize(2).allMatch(sql -> sql.contains("|true|"));
        assertThat(orderLock(locks.get(0))).isTrue();
        assertThat(caseLock(locks.get(1))).isTrue();
        assertThat(connection(locks.get(0))).isEqualTo(connection(locks.get(1)));
    }

    private void assertDistinctTransactionConnections() {
        assertThat(
                        links.stream()
                                .filter(s -> s.startsWith("race-") && s.contains("|true|"))
                                .map(OrderAfterSalesTransactionTest::connection)
                                .distinct()
                                .toList())
                .hasSize(2);
    }

    private static boolean lock(String sql) {
        return sql.endsWith("FOR UPDATE");
    }

    private static boolean orderLock(String sql) {
        return sql.contains("OrderMapper.selectList ") && lock(sql);
    }

    private static boolean caseLock(String sql) {
        return sql.contains("AfterSaleMapper.selectList ") && lock(sql);
    }

    private static String connection(String sql) {
        return sql.split("\\|", 4)[2];
    }

    private Long pending() {
        seedOrder(PAID);
        return sales().apply(BUYER, NO, "fixture").getId();
    }

    private static void seedOrder(int state) {
        seed(LONG_ID, NO, state, CREATED);
    }

    private String caseState() {
        return caseValue("status", String.class);
    }

    private <T> T caseValue(String column, Class<T> type) {
        return independentJdbc.queryForObject(
                "SELECT " + column + " FROM order_after_sale WHERE order_id=?", type, LONG_ID);
    }

    private <T> T caseValueFromOrder(String column, Class<T> type) {
        return independentJdbc.queryForObject(
                "SELECT " + column + " FROM `order` WHERE id=?", type, LONG_ID);
    }

    private JsonNode event(String topic) {
        List<String> payloads =
                independentJdbc.queryForList(
                        "SELECT payload_json FROM message_outbox WHERE topic=?",
                        String.class,
                        topic);
        assertThat(payloads).hasSize(1);
        return JSON.readTree(payloads.getFirst());
    }

    private static OrderRefundedMessage result(
            String no, Long id, int attempt, String status, String refundNo, BigDecimal amount) {
        return new OrderRefundedMessage(
                refundNo,
                no,
                BUYER,
                amount,
                "FULL",
                status,
                CREATED,
                "fixture-refund",
                id,
                "fixture refusal",
                attempt);
    }

    private void deliver(OrderRefundedMessage message) {
        context.getBean(AfterSaleRefundedConsumer.class).onMessage(message);
    }

    private OrderAfterSales sales() {
        return context.getBean(OrderAfterSales.class);
    }

    private OrderAfterSales.Manual manuals() {
        return context.getBean(OrderAfterSales.Manual.class);
    }
}

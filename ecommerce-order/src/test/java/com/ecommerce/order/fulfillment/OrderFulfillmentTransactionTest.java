package com.ecommerce.order.fulfillment;

import static com.ecommerce.common.constant.OrderStatus.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ecommerce.common.dto.OrderDeliveredMessage;
import com.ecommerce.common.dto.OrderInventoryMessage;
import com.ecommerce.common.dto.ShippingDispatchedMessage;
import com.ecommerce.order.aftersale.OrderAfterSales;
import com.ecommerce.order.baseline.OrderMySqlFixture;
import com.ecommerce.order.consumer.OrderDeliveredConsumer;
import com.ecommerce.order.consumer.ShippingDispatchedConsumer;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import tools.jackson.databind.json.JsonMapper;

import java.time.LocalDateTime;

@Execution(ExecutionMode.SAME_THREAD)
@ResourceLock("order-phase1-sandbox")
@EnabledIfEnvironmentVariable(named = "ORDER_PHASE1_MYSQL_PORT", matches = ".+")
class OrderFulfillmentTransactionTest extends OrderMySqlFixture {
    private static final String NO = "FULFILLMENT-ORDER";
    private static final String CONSUMED = OrderInventoryMessage.CONSUMED_TOPIC;
    private static final LocalDateTime CREATED = LocalDateTime.of(2025, 2, 10, 0, 0);
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Test
    void firstAndDuplicateClaimPreserveIdentityAndOtherShippingNumberIsRejected() {
        seedOrder(PAID);
        claims().claim(LONG_ID, "FIRST", 101L, true);
        claims().claim(LONG_ID, "FIRST", 102L, false);
        checkFailure(() -> claims().claim(LONG_ID, "OTHER", 102L, false), 40010006);

        assertThat(count("order_shipping_claim")).isEqualTo(1);
        assertThat(claimValue("FIRST", "shipping_id", Long.class)).isEqualTo(101L);
        assertThat(claimValue("FIRST", "managed", Boolean.class)).isTrue();
        assertThat(claimValue("FIRST", "expires_at", LocalDateTime.class)).isNotNull();
        assertThat(count("message_outbox")).isZero();
        assertThat(links).anyMatch(s -> s.contains("|true|") && orderLock(s));
        assertThat(links).anyMatch(s -> s.contains("ON DUPLICATE KEY UPDATE expires_at"));
    }

    @ParameterizedTest
    @ValueSource(ints = {CANCELLED, REFUNDED})
    void cannotClaimForCancelledOrRefundedOrder(int state) {
        seedOrder(state);
        checkFailure(() -> claims().claim(LONG_ID, "INVALID", null, false), 40010005);
        assertThat(count("order_shipping_claim")).isZero();
    }

    @Test
    void cannotClaimWithoutInventoryOrWithExistingManualRefund() {
        seedOrder(PAID);
        jdbc.update("UPDATE `order` SET inventory_reserved=FALSE WHERE id=?", LONG_ID);
        checkFailure(() -> claims().claim(LONG_ID, "NO-STOCK", null, false), 40010018);
        jdbc.update(
                "UPDATE `order` SET inventory_reserved=TRUE, manual_refund_key='manual:key' WHERE id=?",
                LONG_ID);
        checkFailure(() -> claims().claim(LONG_ID, "MANUAL", null, false), 40010013);
        assertThat(count("order_shipping_claim")).isZero();
    }

    @Test
    void confirmProtectsAgainstUnconfirmedReleaseAndCancelledReleaseOnlyDeletesManaged() {
        seedOrder(PAID);
        claims().claim(LONG_ID, "UNCONFIRMED", null, false);
        claims().releaseUnconfirmed(LONG_ID, "UNCONFIRMED");
        assertThat(count("order_shipping_claim")).isZero();

        claims().claim(LONG_ID, "MANAGED", 201L, true);
        claims().confirm(LONG_ID, "MANAGED");
        claims().releaseUnconfirmed(LONG_ID, "MANAGED");
        assertThat(count("order_shipping_claim")).isEqualTo(1);
        assertThat(claimValue("MANAGED", "expires_at", LocalDateTime.class)).isNull();
        claims().claim(LONG_ID, "MANAGED", 999L, true);
        assertThat(claimValue("MANAGED", "expires_at", LocalDateTime.class)).isNull();
        claims().releaseCancelled(LONG_ID, "MANAGED");
        assertThat(count("order_shipping_claim")).isZero();

        claims().claim(LONG_ID, "UNMANAGED", null, false);
        claims().confirm(LONG_ID, "UNMANAGED");
        claims().releaseCancelled(LONG_ID, "UNMANAGED");
        assertThat(count("order_shipping_claim")).isEqualTo(1);
        assertThat(updateCounts("ShippingClaimMapper.release")).containsExactly(1, 0);
        assertThat(updateCounts("ShippingClaimMapper.releaseManaged")).containsExactly(1, 0);
        assertThat(
                        links.stream()
                                .filter(
                                        sql ->
                                                sql.contains("ShippingClaimMapper.release ")
                                                        || sql.contains(
                                                                "ShippingClaimMapper.confirm ")
                                                        || sql.contains(
                                                                "ShippingClaimMapper.releaseManaged ")))
                .hasSize(6)
                .allMatch(sql -> sql.contains("|false|"));
    }

    @Test
    void duplicateClaimWaitsOnOrderAndOnlyRenewsExistingRow() throws Exception {
        seedOrder(PAID);
        var race =
                race(
                        () -> claims().claim(LONG_ID, "SAME", 123L, true),
                        sql -> sql.startsWith("ShippingClaimMapper.claim "),
                        () -> claims().claim(LONG_ID, "SAME", 456L, false),
                        OrderFulfillmentTransactionTest::orderLock);
        assertThat(race.winner()).isNull();
        assertThat(race.loser()).isNull();
        assertThat(count("order_shipping_claim")).isEqualTo(1);
        assertThat(claimValue("SAME", "shipping_id", Long.class)).isEqualTo(123L);
        assertThat(claimValue("SAME", "managed", Boolean.class)).isTrue();
        assertThat(claimValue("SAME", "expires_at", LocalDateTime.class)).isNotNull();
        assertThat(updateCounts("ShippingClaimMapper.claim")).hasSize(2).first().isEqualTo(1);
        assertThat(updateCounts("ShippingClaimMapper.claim").getLast()).isIn(1, 2);
        assertThat(
                        links.stream()
                                .filter(sql -> sql.startsWith("race-") && orderLock(sql))
                                .map(OrderFulfillmentTransactionTest::connection)
                                .distinct()
                                .toList())
                .hasSize(2);
    }

    @Test
    void unconfirmedReleaseWaitsForConfirmationAndThenMatchesNoRow() throws Exception {
        seedOrder(PAID);
        claims().claim(LONG_ID, "CONFIRM", null, false);
        var transaction =
                new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
        // External transaction holds the first UPDATE until the independent DELETE actually waits.
        var race =
                race(
                        () ->
                                transaction.executeWithoutResult(
                                        ignored -> claims().confirm(LONG_ID, "CONFIRM")),
                        sql -> sql.startsWith("ShippingClaimMapper.confirm "),
                        () -> claims().releaseUnconfirmed(LONG_ID, "CONFIRM"),
                        sql -> sql.startsWith("ShippingClaimMapper.release "));
        assertThat(race.winner()).isNull();
        assertThat(race.loser()).isNull();
        assertThat(count("order_shipping_claim")).isEqualTo(1);
        assertThat(claimValue("CONFIRM", "expires_at", LocalDateTime.class)).isNull();
        assertThat(updateCounts("ShippingClaimMapper.confirm")).containsExactly(1);
        assertThat(updateCounts("ShippingClaimMapper.release")).containsExactly(0);
        assertThat(links)
                .anyMatch(
                        s ->
                                s.startsWith("race-loser|false|")
                                        && s.contains("ShippingClaimMapper.release "));
    }

    @Test
    void qualificationReadMayReleaseOrConfirmExpiredClaimInOriginalAutocommitBoundary() {
        seedOrder(PAID);
        expired(LONG_ID, "DOWN", 800L, true);
        logisticsMode.set(2);
        assertThatThrownBy(() -> afterSales().buyerStatus(BUYER, NO))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Could not verify shipment evidence");
        assertThat(count("order_shipping_claim")).isEqualTo(1);
        assertThat(warehouseWrites).hasValue(0);

        logisticsMode.set(0);
        assertThat(afterSales().buyerStatus(BUYER, NO).canApply()).isTrue();
        assertThat(count("order_shipping_claim")).isZero();
        assertThat(warehouseWrites).hasValue(1);

        expired(LONG_ID, "CANNOT-CANCEL", 801L, true);
        stockMode.set(1);
        assertThat(afterSales().buyerStatus(BUYER, NO).canApply()).isFalse();
        assertThat(warehouseWrites).hasValue(2);
        assertThat(claimValue("CANNOT-CANCEL", "expires_at", LocalDateTime.class)).isNull();
        assertThat(
                        links.stream()
                                .filter(
                                        s ->
                                                s.contains("ShippingClaimMapper.releaseExpired ")
                                                        || s.contains(
                                                                "ShippingClaimMapper.confirmExpired ")))
                .hasSize(2)
                .allMatch(s -> s.contains("|false|"));
        assertThat(evidenceCalls)
                .containsExactly(
                        "logistics:false",
                        "logistics:false",
                        "warehouse:false",
                        "logistics:false",
                        "warehouse:false");
    }

    @Test
    void confirmedManagedWithoutLogisticsRaisesE25WhenWarehouseRejectsCancellation() {
        seedOrder(PAID);
        jdbc.update(
                "INSERT INTO order_shipping_claim(order_id, shipping_no, shipping_id, managed, expires_at) VALUES (?, 'CONFIRMED', 900, TRUE, NULL)",
                LONG_ID);
        stockMode.set(1);
        checkFailure(() -> claims().releaseExpired(LONG_ID), 40010025);
        assertThat(count("order_shipping_claim")).isEqualTo(1);

        stockMode.set(0);
        assertThat(claims().releaseExpired(LONG_ID)).isEqualTo(1);
        assertThat(count("order_shipping_claim")).isZero();
        assertThat(updateCounts("ShippingClaimMapper.releaseManaged")).containsExactly(1);
    }

    @Test
    void existingLogisticsConfirmsExpiredClaimAndDoesNotAttemptWarehouseCancellation() {
        seedOrder(PAID);
        expired(LONG_ID, "DISPATCHED", 800L, true);
        logisticsMode.set(3);
        assertThat(claims().releaseExpired(LONG_ID)).isZero();
        assertThat(claimValue("DISPATCHED", "expires_at", LocalDateTime.class)).isNull();
        assertThat(warehouseWrites).hasValue(0);
        assertThat(updateCounts("ShippingClaimMapper.confirmExpired")).containsExactly(1);
        assertThat(updateCounts("ShippingClaimMapper.releaseExpired")).isEmpty();
    }

    @Test
    void applyingCanReconcileExpiredClaimInsideOriginalOrderTransaction() {
        seedOrder(PAID);
        expired(LONG_ID, "EXPIRED", 804L, true);
        afterSales().apply(BUYER, NO, "fixture after reconciling");
        assertThat(count("order_shipping_claim")).isZero();
        assertThat(count("order_after_sale")).isEqualTo(1);
        assertThat(evidenceCalls).containsExactly("logistics:true", "warehouse:true");
        assertThat(
                        links.stream()
                                .filter(
                                        s ->
                                                orderLock(s)
                                                        || s.contains(
                                                                "ShippingClaimMapper.releaseExpired ")
                                                        || s.contains("AfterSaleMapper.insert "))
                                .map(OrderFulfillmentTransactionTest::connection)
                                .distinct()
                                .toList())
                .hasSize(1);
    }

    @Test
    void dispatchAndDeliveryAdvanceWithSingleOriginalStockConsumption() {
        seedOrder(PAID);
        dispatch(true);
        dispatch(true);
        assertThat(status(LONG_ID)).isEqualTo(SHIPPED);
        deliver(true);
        deliver(true);
        assertThat(status(LONG_ID)).isEqualTo(COMPLETED);
        assertThat(updateCounts("OrderMapper.update")).containsExactly(1, 1);
        assertThat(countTopic(CONSUMED)).isEqualTo(1);
        var payload =
                JSON.readTree(
                        independentJdbc.queryForObject(
                                "SELECT payload_json FROM message_outbox WHERE topic=?",
                                String.class,
                                CONSUMED));
        assertThat(payload.get("orderNo").asText()).isEqualTo(NO);
        assertThat(payload.get("items").get(0).get("skuId").asLong()).isEqualTo(101);
        assertThat(payload.get("items").get(0).get("quantity").asInt()).isEqualTo(2);
        assertThat(links.stream().filter(OrderFulfillmentTransactionTest::orderLock))
                .hasSize(4)
                .allMatch(s -> s.contains("|true|"));
    }

    @Test
    void partialDeliveryBeforeDispatchIsIgnoredButWholeDeliveryCanArriveFirst() {
        seedOrder(PAID);
        deliver(false);
        assertThat(status(LONG_ID)).isEqualTo(PAID);
        assertThat(countTopic(CONSUMED)).isZero();
        deliver(true);
        dispatch(true);
        assertThat(status(LONG_ID)).isEqualTo(COMPLETED);
        assertThat(countTopic(CONSUMED)).isEqualTo(1);
    }

    @Test
    void refundedReservedOrderKeepsOriginalRepeatedConsumptionBehavior() {
        seedOrder(REFUNDED);
        dispatch(true);
        dispatch(true);
        assertThat(status(LONG_ID)).isEqualTo(REFUNDED);
        assertThat(countTopic(CONSUMED)).isEqualTo(2);
        assertThat(updateCounts("OrderMapper.update")).isEmpty();
    }

    @Test
    void wholeDispatchRejectsMissingStockAndRollsBackAfterConsumptionWriteFailure() {
        seedOrder(PAID);
        jdbc.update("UPDATE `order` SET inventory_reserved=FALSE WHERE id=?", LONG_ID);
        assertThatThrownBy(() -> dispatch(true))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("no confirmed inventory reservation");
        jdbc.update("UPDATE `order` SET inventory_reserved=TRUE WHERE id=?", LONG_ID);
        hook.set(
                (sql, after) -> {
                    if (after && sql.startsWith("OutboxMapper.insert ")) {
                        throw new IllegalStateException("fulfillment fixture rollback");
                    }
                });
        try {
            assertThatThrownBy(() -> dispatch(true))
                    .hasStackTraceContaining("fulfillment fixture rollback");
        } finally {
            hook.remove();
        }
        assertThat(status(LONG_ID)).isEqualTo(PAID);
        assertThat(countTopic(CONSUMED)).isZero();
        dispatch(true);
        assertThat(status(LONG_ID)).isEqualTo(SHIPPED);
        assertThat(countTopic(CONSUMED)).isEqualTo(1);
    }

    private static void expired(long id, String no, Long shippingId, boolean managed) {
        jdbc.update(
                """
                INSERT INTO order_shipping_claim(order_id, shipping_no, shipping_id, managed, expires_at)
                VALUES (?, ?, ?, ?, NOW() - INTERVAL 1 DAY)
                """,
                id,
                no,
                shippingId,
                managed);
    }

    private static <T> T claimValue(String no, String column, Class<T> type) {
        return independentJdbc.queryForObject(
                "SELECT "
                        + column
                        + " FROM order_shipping_claim WHERE order_id=? AND shipping_no=?",
                type,
                LONG_ID,
                no);
    }

    private static void seedOrder(int state) {
        seed(LONG_ID, NO, state, CREATED);
    }

    private static boolean orderLock(String link) {
        return link.contains("OrderMapper.selectList ") && link.endsWith("FOR UPDATE");
    }

    private static String connection(String link) {
        return link.split("\\|", 4)[2];
    }

    private static OrderFulfillment.Claims claims() {
        return context.getBean(OrderFulfillment.Claims.class);
    }

    private static OrderAfterSales afterSales() {
        return context.getBean(OrderAfterSales.class);
    }

    private static void dispatch(boolean wholeOrder) {
        var message = new ShippingDispatchedMessage();
        message.setOrderId(LONG_ID);
        message.setWholeOrder(wholeOrder);
        context.getBean(ShippingDispatchedConsumer.class).onMessage(message);
    }

    private static void deliver(boolean wholeOrder) {
        context.getBean(OrderDeliveredConsumer.class)
                .onMessage(
                        new OrderDeliveredMessage(
                                101L,
                                LONG_ID,
                                NO,
                                BUYER,
                                "fixture-tx",
                                "fixture-sign",
                                CREATED,
                                CREATED,
                                wholeOrder));
    }
}

package com.ecommerce.order.fulfillment;

import static com.ecommerce.common.constant.OrderStatus.PAID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.inOrder;

import com.ecommerce.order.aftersale.OrderAfterSales;
import com.ecommerce.order.baseline.OrderMySqlFixture;
import com.ecommerce.order.client.WarehouseShipmentClient;
import com.ecommerce.order.fulfillment.evidence.ClaimCleanup;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.LocalDateTime;

@Execution(ExecutionMode.SAME_THREAD)
@ResourceLock("order-phase1-sandbox")
@EnabledIfEnvironmentVariable(named = "ORDER_PHASE1_MYSQL_PORT", matches = ".+")
class ShippingEvidenceTransactionTest extends OrderMySqlFixture {
    private static final String ORDER_NO = "SHIPPING-EVIDENCE";
    private static final LocalDateTime EXPIRED = LocalDateTime.of(2025, 2, 10, 0, 0);

    @BeforeEach
    void paidOrder() {
        seed(LONG_ID, ORDER_NO, PAID, EXPIRED);
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 2, 6, 7, 8})
    void unavailableLogisticsNeverAllowsRefundOrCallsWarehouse(int mode) {
        insertClaim("EXPIRED", 101L, true, EXPIRED);
        logisticsMode.set(mode);
        String message =
                switch (mode) {
                    case 1 -> "fixture logistics unavailable";
                    case 8 -> "Shipping summary is missing";
                    default -> "Could not verify shipment evidence";
                };

        assertThatThrownBy(this::buyerStatus)
                .isInstanceOf(IllegalStateException.class)
                .hasMessage(message);
        assertThat(evidenceCalls).containsExactly("logistics:false");
        assertThat(updateCounts("ShippingClaimMapper.confirmExpired")).isEmpty();
        assertThat(updateCounts("ShippingClaimMapper.releaseExpired")).isEmpty();
        assertThat(expiry("EXPIRED")).isEqualTo(EXPIRED);
    }

    @ParameterizedTest
    @ValueSource(ints = {2, 3, 4, 5})
    void unavailableWarehouseNeverAllowsRefundOrMutatesClaim(int mode) {
        insertClaim("EXPIRED", 101L, true, EXPIRED);
        stockMode.set(mode);

        assertThatThrownBy(this::buyerStatus)
                .isInstanceOf(IllegalStateException.class)
                .hasMessage(
                        mode == 4
                                ? "fixture warehouse transport"
                                : "Could not verify shipment evidence");
        assertThat(evidenceCalls).containsExactly("logistics:false", "warehouse:false");
        assertThat(updateCounts("ShippingClaimMapper.confirmExpired")).isEmpty();
        assertThat(updateCounts("ShippingClaimMapper.releaseExpired")).isEmpty();
        assertThat(expiry("EXPIRED")).isEqualTo(EXPIRED);
    }

    @Test
    void managedWithoutShipmentIdFailsButNonManagedAllowsRefund() {
        insertClaim("MANAGED", null, true, EXPIRED);
        assertThatThrownBy(this::buyerStatus)
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Managed claim has no shipment ID");
        assertThat(expiry("MANAGED")).isEqualTo(EXPIRED);
        independentJdbc.update(
                "UPDATE order_shipping_claim SET managed=FALSE WHERE order_id=?", LONG_ID);

        assertThat(buyerStatus().canApply()).isTrue();
        assertThat(updateCounts("ShippingClaimMapper.releaseExpired")).containsExactly(1);
        assertThat(evidenceCalls).containsExactly("logistics:false", "logistics:false");
        assertThat(count("order_shipping_claim")).isZero();
    }

    @Test
    void currentExpiredNumberIsExcludedAndRenewedWithoutRemoteEvidence() {
        insertClaim("CURRENT", 101L, true, EXPIRED);
        logisticsMode.set(1);
        claims().claim(LONG_ID, "CURRENT", 102L, false);

        assertThat(expiry("CURRENT")).isAfter(EXPIRED);
        assertThat(
                        independentJdbc.queryForObject(
                                "SELECT shipping_id FROM order_shipping_claim WHERE order_id=?",
                                Long.class,
                                LONG_ID))
                .isEqualTo(101L);
        assertThat(evidenceCalls).isEmpty();
        assertThat(count("order_shipping_claim")).isEqualTo(1);
    }

    @Test
    void activeClaimShortCircuitsAndExpiredClaimsAreReconciledByTimeThenNumber() {
        insertClaim("Z-FIRST", 101L, true, EXPIRED.minusSeconds(1));
        insertClaim("B-LATER", 103L, true, EXPIRED);
        insertClaim("A-LATER", 102L, true, EXPIRED);
        insertClaim("ACTIVE", 104L, true, LocalDateTime.of(2099, 1, 1, 0, 0));
        assertThat(buyerStatus().canApply()).isFalse();
        assertThat(evidenceCalls).isEmpty();
        assertThat(count("order_shipping_claim")).isEqualTo(4);

        var warehouse = context.getBean(WarehouseShipmentClient.class);
        clearInvocations(warehouse);
        var calls = inOrder(warehouse);
        assertThat(claims().releaseExpired(LONG_ID)).isEqualTo(3);
        calls.verify(warehouse).cancelUnshipped(101L);
        calls.verify(warehouse).cancelUnshipped(102L);
        calls.verify(warehouse).cancelUnshipped(103L);
        calls.verifyNoMoreInteractions();
        assertThat(links).anyMatch(line -> line.contains("ORDER BY expires_at, shipping_no"));
        assertThat(updateCounts("ShippingClaimMapper.releaseExpired")).containsExactly(1, 1, 1);
        assertThat(count("order_shipping_claim")).isEqualTo(1);
        assertThat(expiry("ACTIVE")).isNotNull();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void zeroRowsKeepsOriginalEvidenceDecision(boolean hasLogistics) {
        insertClaim("EXPIRED", null, false, EXPIRED);
        logisticsMode.set(hasLogistics ? 3 : 0);
        hook.set(
                (sql, after) -> {
                    if (after && sql.startsWith("ShippingClaimMapper.findExpiredForOrder ")) {
                        assertThat(
                                        independentJdbc.update(
                                                "DELETE FROM order_shipping_claim WHERE order_id=?",
                                                LONG_ID))
                                .isEqualTo(1);
                    }
                });
        try {
            assertThat(buyerStatus().canApply()).isEqualTo(!hasLogistics);
        } finally {
            hook.remove();
        }

        assertThat(
                        updateCounts(
                                hasLogistics
                                        ? "ShippingClaimMapper.confirmExpired"
                                        : "ShippingClaimMapper.releaseExpired"))
                .containsExactly(0);
        assertThat(evidenceCalls).containsExactly("logistics:false");
        assertThat(count("order_shipping_claim")).isZero();
    }

    @ParameterizedTest(name = "cleanup hasLogistics={0}, renew={1}")
    @CsvSource({"false, false", "false, true", "true, false", "true, true"})
    void cleanupOnlyMutatesClaimsStillExpiredAfterScan(boolean hasLogistics, boolean renew) {
        insertClaim("EXPIRED", 101L, false, EXPIRED);
        logisticsMode.set(hasLogistics ? 3 : 0);

        class Scan {
            int hits;
            LocalDateTime renewedUntil;

            void observe(String sql, boolean after) {
                if (!after || !sql.startsWith("ShippingClaimMapper.findExpired ")) return;
                hits++;
                assertThat(evidenceCalls).isEmpty();
                if (!renew) return;

                assertThat(
                                independentJdbc.update(
                                        """
                                        UPDATE order_shipping_claim SET expires_at = NOW() + INTERVAL 1 HOUR
                                        WHERE order_id = ? AND shipping_no = ? AND expires_at <= NOW()
                                        """,
                                        LONG_ID,
                                        "EXPIRED"))
                        .isEqualTo(1);
                renewedUntil = expiry("EXPIRED");
            }
        }
        var scan = new Scan();
        hook.set(scan::observe);
        try {
            context.getBean(ClaimCleanup.class).cleanup();
        } finally {
            hook.remove();
        }

        assertThat(scan.hits).isEqualTo(1);
        assertThat(evidenceCalls).containsExactly("logistics:false");
        assertThat(warehouseWrites).hasValue(0);
        String confirm = "ShippingClaimMapper.confirmExpired";
        String release = "ShippingClaimMapper.releaseExpired";
        assertThat(updateCounts(hasLogistics ? confirm : release)).containsExactly(renew ? 0 : 1);
        assertThat(updateCounts(hasLogistics ? release : confirm)).isEmpty();

        if (!renew && !hasLogistics) {
            assertThat(count("order_shipping_claim")).isZero();
            return;
        }
        assertThat(count("order_shipping_claim")).isEqualTo(1);
        assertThat(
                        independentJdbc.queryForObject(
                                """
                                SELECT COUNT(*) FROM order_shipping_claim
                                WHERE order_id = ? AND shipping_no = ? AND shipping_id = ? AND managed = FALSE
                                """,
                                Integer.class,
                                LONG_ID,
                                "EXPIRED",
                                101L))
                .isEqualTo(1);
        if (renew) {
            assertThat(expiry("EXPIRED"))
                    .isEqualTo(scan.renewedUntil)
                    .isAfter(independentJdbc.queryForObject("SELECT NOW()", LocalDateTime.class));
        } else {
            assertThat(expiry("EXPIRED")).isNull();
        }
    }

    @Test
    void localRollbackDoesNotUndoWarehouseCancellationRequest() {
        insertClaim("EXPIRED", 101L, true, EXPIRED);
        hook.set(
                (sql, after) -> {
                    if (after && sql.startsWith("AfterSaleMapper.insert ")) {
                        assertThat(expiry("EXPIRED")).isEqualTo(EXPIRED);
                        throw new IllegalStateException("fixture failure after case insert");
                    }
                });
        try {
            assertThatThrownBy(() -> afterSales().apply(BUYER, ORDER_NO, "fixture"))
                    .isInstanceOf(RuntimeException.class)
                    .hasRootCauseMessage("fixture failure after case insert");
        } finally {
            hook.remove();
        }

        assertThat(links)
                .filteredOn(
                        line ->
                                line.contains("OrderMapper.selectList ")
                                                && line.endsWith("FOR UPDATE")
                                        || line.contains("ShippingClaimMapper.releaseExpired ")
                                        || line.contains("AfterSaleMapper.insert "))
                .hasSize(3)
                .allMatch(line -> line.contains("|true|"))
                .extracting(line -> line.split("\\|", 4)[2])
                .satisfies(connections -> assertThat(connections.stream().distinct()).hasSize(1));
        assertThat(updateCounts("ShippingClaimMapper.releaseExpired")).containsExactly(1);
        assertThat(updateCounts("AfterSaleMapper.insert")).containsExactly(1);
        assertThat(expiry("EXPIRED")).isEqualTo(EXPIRED);
        assertThat(
                        independentJdbc.queryForObject(
                                "SELECT COUNT(*) FROM order_after_sale", Integer.class))
                .isZero();
        assertThat(evidenceCalls).containsExactly("logistics:true", "warehouse:true");
        assertThat(warehouseWrites).hasValue(1);
    }

    private static void insertClaim(
            String number, Long shipmentId, boolean managed, LocalDateTime expires) {
        jdbc.update(
                """
                INSERT INTO order_shipping_claim(order_id, shipping_no, shipping_id, managed, expires_at)
                VALUES (?, ?, ?, ?, ?)
                """,
                LONG_ID,
                number,
                shipmentId,
                managed,
                expires);
    }

    private static LocalDateTime expiry(String number) {
        return independentJdbc.queryForObject(
                "SELECT expires_at FROM order_shipping_claim WHERE order_id=? AND shipping_no=?",
                LocalDateTime.class,
                LONG_ID,
                number);
    }

    private OrderAfterSales.BuyerStatus buyerStatus() {
        return afterSales().buyerStatus(BUYER, ORDER_NO);
    }

    private static OrderAfterSales afterSales() {
        return context.getBean(OrderAfterSales.class);
    }

    private static OrderFulfillment.Claims claims() {
        return context.getBean(OrderFulfillment.Claims.class);
    }
}

package com.ecommerce.order.fulfillment;

import static com.ecommerce.common.constant.OrderStatus.PAID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ecommerce.common.dto.ManualRefundCommand;
import com.ecommerce.order.aftersale.OrderAfterSales;
import com.ecommerce.order.baseline.OrderMySqlFixture;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Execution(ExecutionMode.SAME_THREAD)
@ResourceLock("order-phase1-sandbox")
@EnabledIfEnvironmentVariable(named = "ORDER_PHASE1_MYSQL_PORT", matches = ".+")
class ShippingRefundInterlockTest extends OrderMySqlFixture {
    private static final String ORDER_NO = "SHIPPING-REFUND-INTERLOCK";
    private static final LocalDateTime CREATED = LocalDateTime.of(2025, 2, 10, 0, 0);

    @BeforeEach
    void paidOrder() {
        seed(LONG_ID, ORDER_NO, PAID, CREATED);
    }

    @ParameterizedTest
    @ValueSource(strings = {"PENDING", "REFUNDING", "REJECTED", "FAILED"})
    void claimLocksCaseAfterEvidenceAndKeepsOriginalBlockingStates(String status) {
        context.getBean(OrderAfterSales.class).apply(BUYER, ORDER_NO, "fixture");
        jdbc.update("UPDATE order_after_sale SET status=? WHERE order_id=?", status, LONG_ID);
        links.clear();

        boolean blocked = status.equals("PENDING") || status.equals("REFUNDING");
        if (blocked) {
            checkFailure(this::claim, 40010013);
        } else {
            claim();
        }

        assertThat(links)
                .extracting(ShippingRefundInterlockTest::statement)
                .startsWith(
                        "OrderMapper.selectList",
                        "ShippingClaimMapper.existsOtherForOrder",
                        "ShippingClaimMapper.findExpiredForOrder",
                        "ShippingClaimMapper.existsOtherForOrder",
                        "AfterSaleMapper.selectList")
                .hasSize(blocked ? 5 : 6);
        assertThat(links.get(0)).endsWith("FOR UPDATE");
        assertThat(links.get(4)).endsWith("FOR UPDATE");
        assertThat(links).allMatch(line -> line.contains("|true|"));
        assertThat(links.stream().map(line -> line.split("\\|", 4)[2]).distinct()).hasSize(1);
        assertThat(count("order_shipping_claim")).isEqualTo(blocked ? 0 : 1);
        assertThat(count("message_outbox")).isZero();
    }

    @Test
    void manualKeySkipsCaseLockOnlyAfterEvidenceChecks() {
        setManualKey();
        checkFailure(this::claim, 40010013);
        assertThat(links)
                .extracting(ShippingRefundInterlockTest::statement)
                .containsExactly(
                        "OrderMapper.selectList",
                        "ShippingClaimMapper.existsOtherForOrder",
                        "ShippingClaimMapper.findExpiredForOrder",
                        "ShippingClaimMapper.existsOtherForOrder");
        assertThat(links.getFirst()).endsWith("FOR UPDATE");
        assertThat(count("order_shipping_claim")).isZero();
        assertThat(count("message_outbox")).isZero();
    }

    @Test
    void activeOtherClaimAndUnavailableEvidenceTakePrecedenceOverManualKey() {
        setManualKey();
        jdbc.update(
                """
                INSERT INTO order_shipping_claim(order_id, shipping_no, managed, expires_at)
                VALUES (?, 'OTHER', FALSE, NULL)
                """,
                LONG_ID);
        checkFailure(this::claim, 40010006);
        assertThat(links)
                .extracting(ShippingRefundInterlockTest::statement)
                .containsExactly(
                        "OrderMapper.selectList", "ShippingClaimMapper.existsOtherForOrder");

        links.clear();
        jdbc.update(
                "UPDATE order_shipping_claim SET expires_at=? WHERE order_id=?", CREATED, LONG_ID);
        logisticsMode.set(2);
        assertThatThrownBy(this::claim)
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Could not verify shipment evidence");
        assertThat(links)
                .extracting(ShippingRefundInterlockTest::statement)
                .containsExactly(
                        "OrderMapper.selectList",
                        "ShippingClaimMapper.existsOtherForOrder",
                        "ShippingClaimMapper.findExpiredForOrder");
        assertThat(links.getFirst()).endsWith("FOR UPDATE");
        assertThat(evidenceCalls).containsExactly("logistics:true");
        assertThat(count("order_shipping_claim")).isEqualTo(1);
        assertThat(count("order_after_sale")).isZero();
        assertThat(count("message_outbox")).isZero();
        assertThat(
                        independentJdbc.queryForObject(
                                "SELECT manual_refund_key FROM `order` WHERE id=?",
                                String.class,
                                LONG_ID))
                .isEqualTo("fixture-key");
    }

    @Test
    void manualRefundWithOtherKeySkipsCaseLockAndKeepsOriginalError() {
        setManualKey();
        checkFailure(
                () ->
                        context.getBean(OrderAfterSales.Manual.class)
                                .requestManualRefund(
                                        ORDER_NO,
                                        new ManualRefundCommand(
                                                "another", "fixture", BigDecimal.ONE, false)),
                40010024);

        assertThat(links.getFirst()).endsWith("FOR UPDATE");
        assertThat(links)
                .noneMatch(
                        line ->
                                line.contains("AfterSaleMapper.")
                                        || line.contains("ShippingClaimMapper."));
        assertThat(evidenceCalls).isEmpty();
        assertThat(count("message_outbox")).isZero();
    }

    private void setManualKey() {
        jdbc.update("UPDATE `order` SET manual_refund_key='fixture-key' WHERE id=?", LONG_ID);
    }

    private void claim() {
        context.getBean(OrderFulfillment.Claims.class).claim(LONG_ID, "CURRENT", null, false);
    }

    private static String statement(String link) {
        return link.split("\\|", 4)[3].split(" ", 2)[0];
    }
}

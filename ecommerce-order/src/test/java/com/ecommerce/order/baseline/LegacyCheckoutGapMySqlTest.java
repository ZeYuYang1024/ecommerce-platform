package com.ecommerce.order.baseline;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.ecommerce.common.result.Result;
import com.ecommerce.order.client.CouponClient;
import com.ecommerce.order.client.MemberClient;
import com.ecommerce.order.client.dto.CouponUseRequest;
import com.ecommerce.order.client.dto.MemberPointsReserveRequest;
import com.ecommerce.order.client.dto.MemberPointsReserveResponse;
import com.ecommerce.order.dto.request.CreateOrderRequest;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.springframework.aop.support.AopUtils;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Historical counterexamples. Only the order side runs production services. */
@Execution(ExecutionMode.SAME_THREAD)
@ResourceLock("order-phase1-sandbox")
@EnabledIfEnvironmentVariable(named = "ORDER_PHASE1_MYSQL_PORT", matches = ".+")
class LegacyCheckoutGapMySqlTest extends OrderMySqlFixture {
    private JdbcTemplate assets;
    private MemberClient member;
    private CouponClient coupon;
    private String reservedOrder;
    private CouponUseRequest delayed;

    @BeforeEach
    void prepareAssets() {
        assertThat(AopUtils.isAopProxy(checkout)).isTrue();
        assets = new JdbcTemplate(new DriverManagerDataSource(
                ds.getUrl().replace("/ecommerce_order?", "/ecommerce_member?"),
                "phase0_asset", ds.getPassword()));
        assets.update("DELETE FROM points_reservation WHERE reservation_no='PR-GAP'");
        assets.update("DELETE FROM ecommerce_coupon.user_coupon WHERE id=901");
        assets.update("INSERT INTO ecommerce_coupon.user_coupon(id,user_id,template_id) VALUES(901,?,1)", BUYER);
        member = context.getBean(MemberClient.class);
        coupon = context.getBean(CouponClient.class);
    }

    private CreateOrderRequest withPoints(boolean loseReply) {
        doAnswer(call -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
            MemberPointsReserveRequest r = call.getArgument(0);
            reservedOrder = r.getOrderNo();
            assets.update("""
                    INSERT INTO points_reservation(id,reservation_no,user_id,order_no,scene_type,
                        reserved_points,status,idempotency_key)
                    VALUES(1,'PR-GAP',?,?,?,?,'RESERVED',?)
                    """, r.getUserId(), reservedOrder, r.getSceneType(), r.getPoints(), r.getIdempotencyKey());
            if (loseReply) throw new IllegalStateException("lost reserve reply");
            var response = new MemberPointsReserveResponse();
            response.setReservationNo("PR-GAP");
            response.setReservedPoints(r.getPoints());
            response.setStatus("RESERVED");
            return Result.ok(response);
        }).when(member).reservePoints(any());
        var req = request("phase0", true);
        req.setUsePoints(true);
        req.setPointsToUse(200);
        return req;
    }

    private void assertOrphan() {
        assertThat(count("`order`")).isZero();
        assertThat(count("order_item")).isZero();
        assertThat(countTopic("order-created")).isZero();
        checkFailure(() -> checkout.recover(BUYER, "phase0"), 40010001);
        assertThat(assets.queryForObject("""
                SELECT reserved_points FROM points_reservation
                WHERE order_no=? AND user_id=? AND status='RESERVED' AND released_points=0
                """, Integer.class, reservedOrder, BUYER)).isEqualTo(200);
        verify(member, never()).releasePoints(any(), any());
    }

    @Test
    void committedReservationSurvivesLostReply() {
        var req = withPoints(true);
        assertThatThrownBy(() -> checkout.place(BUYER, req)).hasMessage("lost reserve reply");
        assertOrphan();
        assertThat(countTopic("coupon-release")).isZero();
        assertThat(boundOrder()).isNull();
    }

    @Test
    void rollbackAfterSuccessfulReturnOnlySchedulesCouponRelease() {
        var req = withPoints(false);
        allowUse();
        new TransactionTemplate(context.getBean(PlatformTransactionManager.class))
                .executeWithoutResult(status -> {
                    assertThat(checkout.place(BUYER, req).getOrderNo()).isEqualTo(reservedOrder);
                    assertThat(independentJdbc.queryForObject("SELECT COUNT(*) FROM `order`", Integer.class)).isZero();
                    status.setRollbackOnly();
                });
        assertOrphan();
        assertThat(boundOrder()).isEqualTo(reservedOrder);
        assertThat(releaseFromOutbox()).isOne();
        assertThat(boundOrder()).isNull();
    }

    private void delayUse() {
        doAnswer(call -> {
            delayed = call.getArgument(0);
            throw new IllegalStateException("use timeout");
        }).when(coupon).use(any());
        assertThatThrownBy(() -> checkout.place(BUYER, request("phase0", true)))
                .hasMessage("use timeout");
        assertThat(count("`order`")).isZero();
        assertThat(countTopic("order-created")).isZero();
    }

    @Test
    void releaseBeforeDelayedUseLeavesCouponBoundWithoutOrder() {
        delayUse();
        assertThat(releaseFromOutbox()).isZero();
        use(delayed);
        assertThat(boundOrder()).isEqualTo(delayed.getOrderNo());
        checkFailure(() -> checkout.recover(BUYER, "phase0"), 40010001);
    }

    @Test
    void lateReleaseClearsCouponOfCommittedSameKeyRetry() {
        delayUse();
        allowUse();
        var retry = checkout.place(BUYER, request("phase0", true));
        assertThat(retry.getOrderNo()).isEqualTo(delayed.getOrderNo());
        assertThat(boundOrder()).isEqualTo(retry.getOrderNo());
        assertThat(releaseFromOutbox()).isOne();
        assertThat(boundOrder()).isNull();
        assertThat(checkout.recover(BUYER, "phase0").getUserCouponId()).isEqualTo(901L);
        assertThat(countTopic("order-created")).isOne();
    }

    private void allowUse() {
        doAnswer(call -> {
            use(call.getArgument(0));
            return Result.ok();
        }).when(coupon).use(any());
    }

    // Mirror the two UserCouponMapper CAS predicates on independent autocommit connections.
    private void use(CouponUseRequest r) {
        assertThat(assets.update("""
                UPDATE ecommerce_coupon.user_coupon SET status=1,order_no=?,used_at=NOW()
                WHERE id=? AND status=0
                """, r.getOrderNo(), r.getUserCouponId())).isOne();
    }

    private int releaseFromOutbox() {
        assertThat(countTopic("coupon-release")).isOne();
        var payload = golden.parse(jdbc.queryForObject(
                "SELECT payload_json FROM message_outbox WHERE topic='coupon-release'", String.class));
        return assets.update("""
                UPDATE ecommerce_coupon.user_coupon SET status=0,order_no=NULL,used_at=NULL
                WHERE id=? AND status=1 AND order_no=?
                """, payload.get("userCouponId").asLong(), payload.get("orderNo").asText());
    }

    private String boundOrder() {
        return assets.queryForObject(
                "SELECT order_no FROM ecommerce_coupon.user_coupon WHERE id=901", String.class);
    }
}

package com.ecommerce.order.checkout;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.ecommerce.common.dto.CouponVerifyVO;
import com.ecommerce.common.dto.SeckillOrderMessage;
import com.ecommerce.common.result.BusinessException;
import com.ecommerce.common.result.Result;
import com.ecommerce.order.baseline.OrderMySqlFixture;
import com.ecommerce.order.client.CouponClient;
import com.ecommerce.order.client.LogisticsClient;
import com.ecommerce.order.client.MemberClient;
import com.ecommerce.order.client.ProductSpuClient;
import com.ecommerce.order.client.dto.CouponUseRequest;
import com.ecommerce.order.client.dto.CouponVerifyRequest;
import com.ecommerce.order.client.dto.FulfillmentSummaryVO;
import com.ecommerce.order.client.dto.MemberPointsReservationReleaseRequest;
import com.ecommerce.order.client.dto.MemberPointsReserveRequest;
import com.ecommerce.order.client.dto.MemberPointsReserveResponse;
import com.ecommerce.order.dto.request.CreateOrderRequest;
import com.ecommerce.order.dto.response.OrderVO;

import tools.jackson.databind.json.JsonMapper;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.slf4j.LoggerFactory;
import org.springframework.aop.support.AopUtils;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.interceptor.TransactionAttributeSource;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.ThrowableProxy;
import ch.qos.logback.core.read.ListAppender;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

@Execution(ExecutionMode.SAME_THREAD)
@ResourceLock("order-phase1-sandbox")
@EnabledIfEnvironmentVariable(named = "ORDER_PHASE1_MYSQL_PORT", matches = ".+")
class OrderCheckoutTransactionTest extends OrderMySqlFixture {
    private static final String CONFLICT = "这次结算已绑定其他商品或地址";
    private ProductSpuClient product;
    private CouponClient coupon;
    private MemberClient member;
    private LogisticsClient logistics;

    @BeforeEach
    void checkoutClients() {
        product = context.getBean(ProductSpuClient.class);
        coupon = context.getBean(CouponClient.class);
        member = context.getBean(MemberClient.class);
        logistics = context.getBean(LogisticsClient.class);
        org.mockito.Mockito.reset(product, coupon, member, logistics);
        when(product.batchQuerySkus(anyList()))
                .thenAnswer(
                        call -> {
                            List<Long> ids = call.getArgument(0);
                            return Result.ok(
                                    ids.stream().map(OrderCheckoutTransactionTest::sku).toList());
                        });
        var verification = new CouponVerifyVO();
        verification.setValid(true);
        verification.setDiscount(new BigDecimal("1.00"));
        when(coupon.verify(any())).thenReturn(Result.ok(verification));
        when(coupon.use(any())).thenReturn(Result.ok());
        when(logistics.getFulfillmentSummary(anyList()))
                .thenAnswer(
                        call -> {
                            List<Long> ids = call.getArgument(0);
                            return Result.ok(
                                    ids.stream()
                                            .map(
                                                    id -> {
                                                        var summary = new FulfillmentSummaryVO();
                                                        summary.setOrderId(id);
                                                        summary.setFulfillmentStatus(
                                                                "WAITING_SHIP");
                                                        return summary;
                                                    })
                                            .toList());
                        });
    }

    @Test
    void checkoutOwnsTheWriteTransactionAndRecoveryDoesNotStartOne() throws Exception {
        assertThat(context.getBeansOfType(OrderCheckout.class)).hasSize(1);
        assertThat(context.getBeansOfType(OrderCheckout.SeckillIntake.class)).hasSize(1);
        var checkout = context.getBean(OrderCheckout.class);
        assertThat(AopUtils.isAopProxy(checkout)).isTrue();
        assertThat(AopUtils.isAopProxy(seckill)).isTrue();

        var attributes = context.getBean(TransactionAttributeSource.class);
        var implementation = AopUtils.getTargetClass(checkout);
        assertThat(
                        attributes
                                .getTransactionAttribute(
                                        OrderCheckout.class.getMethod(
                                                "place", Long.class, CreateOrderRequest.class),
                                        implementation)
                                .getPropagationBehavior())
                .isEqualTo(TransactionDefinition.PROPAGATION_REQUIRED);
        assertThat(
                        attributes.getTransactionAttribute(
                                OrderCheckout.class.getMethod("recover", Long.class, String.class),
                                implementation))
                .isNull();
        assertThat(
                        attributes.getTransactionAttribute(
                                OrderCheckout.class.getMethod(
                                        "cleanPurchasedCart", Long.class, String.class, List.class),
                                implementation))
                .isNull();
        var placed = checkout.place(BUYER, request("transaction-owner", false));
        assertThat(recover(BUYER, "transaction-owner").getId()).isEqualTo(placed.getId());
        assertCreated(1);
        assertThat(links)
                .anyMatch(
                        sql -> sql.startsWith("main|true|") && sql.contains("OrderMapper.insert"));
        assertThat(links)
                .anyMatch(
                        sql ->
                                sql.startsWith("main|false|")
                                        && sql.contains("OrderMapper.selectList"));
    }

    @Test
    void sameBuyerAndFingerprintReplayStoredDetailsAndRecoverWithLogistics() {
        var request = request("checkout-replay", true);
        request.getItems().getFirst().setPrice("0.01");
        request.getItems().getFirst().setSpuId(999L);
        request.getItems().getFirst().setName("untrusted name");
        var first = place(BUYER, request);
        var replay = place(BUYER, request("checkout-replay", true));

        assertThat(first.getItems()).isEmpty();
        assertThat(replay.getId()).isEqualTo(first.getId());
        assertThat(replay.getUserCouponId()).isEqualTo(901L);
        assertThat(replay.getReceiverAddress()).isEqualTo("Fixture address");
        assertThat(replay.getTotalAmount()).isEqualByComparingTo("19.00");
        assertThat(replay.getItems())
                .singleElement()
                .satisfies(
                        item -> {
                            assertThat(item.getSkuId()).isEqualTo(101L);
                            assertThat(item.getSpuId()).isEqualTo(201L);
                            assertThat(item.getName()).isEqualTo("Fixture item");
                            assertThat(item.getPrice()).isEqualByComparingTo("10.00");
                        });
        assertThat(
                        jdbc.queryForObject(
                                """
                SELECT COUNT(*) FROM order_item WHERE order_id=? AND merchant_id=77 AND merchant_scope_recorded=TRUE
                """,
                                Integer.class,
                                first.getId()))
                .isEqualTo(1);
        assertThat(fingerprint(first.getId())).matches("[a-f0-9]{64}");
        assertCreated(1);
        verify(product).batchQuerySkus(List.of(101L));
        verify(coupon)
                .verify(
                        new CouponVerifyRequest(
                                901L,
                                BUYER,
                                new BigDecimal("20.00"),
                                Map.of(77L, new BigDecimal("20.00"))));
        verify(coupon).use(new CouponUseRequest(901L, first.getOrderNo()));
        verifyNoInteractions(member, logistics);

        var recovered = recover(BUYER, "checkout-replay");
        assertThat(recovered.getItems()).usingRecursiveComparison().isEqualTo(replay.getItems());
        assertThat(recovered.getFulfillmentStatus()).isEqualTo("WAITING_SHIP");
        verify(logistics).getFulfillmentSummary(List.of(first.getId()));
    }

    @Test
    void differentFingerprintOrCouponRejectsBeforeRemoteWorkAndOtherBuyerCanUseSameRequestId() {
        var first = place(BUYER, request("shared-key", false));
        var changed = request("shared-key", false);
        changed.setReceiverAddress("Another address");
        assertThatThrownBy(() -> place(BUYER, changed)).hasMessage(CONFLICT);
        checkFailure(() -> place(BUYER, request("shared-key", true)), 40010020);
        assertCreated(1);
        verify(product).batchQuerySkus(List.of(101L));
        verifyNoInteractions(coupon, member, logistics);

        var other = place(BUYER + 1, request("shared-key", false));
        assertThat(other.getOrderNo()).isNotEqualTo(first.getOrderNo());
        assertThat(fingerprint(other.getId())).isEqualTo(fingerprint(first.getId()));
        assertThat(recover(BUYER + 1, "shared-key").getId()).isEqualTo(other.getId());
        assertCreated(2);
        verify(product, times(2)).batchQuerySkus(List.of(101L));
    }

    @Test
    void equalConcurrentFirstRequestsWaitThenReplayWinnerViaLockingRead() throws Exception {
        verifyConcurrentCheckout(false);
    }

    @Test
    void conflictingConcurrentFirstRequestsWaitThenRejectViaLockingRead() throws Exception {
        verifyConcurrentCheckout(true);
    }

    private void verifyConcurrentCheckout(boolean conflicting) throws Exception {
        var winner = new AtomicReference<OrderVO>();
        var loser = new AtomicReference<OrderVO>();
        var second = request("concurrent-first", true);
        if (conflicting) second.setReceiverAddress("Conflicting address");
        var race =
                race(
                        () -> winner.set(place(BUYER, request("concurrent-first", true))),
                        sql -> sql.startsWith("OrderMapper.insert INSERT"),
                        () -> loser.set(place(BUYER, second)),
                        sql -> sql.startsWith("OrderMapper.insert INSERT"));

        assertThat(race.winner()).isNull();
        assertThat(winner.get().getItems()).isEmpty();
        assertThat(links)
                .anyMatch(
                        sql ->
                                sql.startsWith("race-loser|true|")
                                        && sql.contains("client_request_id = ?")
                                        && sql.endsWith("FOR UPDATE"));
        assertThat(
                        links.stream()
                                .filter(sql -> sql.contains("OrderMapper.insert INSERT"))
                                .map(sql -> sql.split("\\|", 4)[2])
                                .distinct()
                                .toList())
                .hasSize(2);
        if (conflicting) {
            assertThat(race.loser()).hasMessage(CONFLICT);
            assertThat(loser.get()).isNull();
        } else {
            assertThat(race.loser()).isNull();
            assertThat(loser.get().getId()).isEqualTo(winner.get().getId());
            // The losing transaction's locking order read sees the winner, but its plain
            // item read still uses the snapshot established by the initial missing-order lookup.
            assertThat(loser.get().getItems()).isEmpty();
        }
        assertCreated(1);
        assertThat(fingerprint(winner.get().getId())).matches("[a-f0-9]{64}");
        verify(product, times(2)).batchQuerySkus(List.of(101L));
        verify(coupon, times(2))
                .verify(
                        new CouponVerifyRequest(
                                901L,
                                BUYER,
                                new BigDecimal("20.00"),
                                Map.of(77L, new BigDecimal("20.00"))));
        verify(coupon).use(new CouponUseRequest(901L, winner.get().getOrderNo()));
        verifyNoInteractions(member, logistics);
        if (!conflicting) {
            assertThat(place(BUYER, request("concurrent-first", true)).getItems()).hasSize(1);
        }
    }

    @Test
    void nullRequestIdKeepsRawDuplicateKeyExceptionAfterDatabaseCollision() {
        beforeOrderInsert.set(
                order -> {
                    assertThat(order.getClientRequestId()).isNull();
                    // Use a separate connection to commit a row with the generated number before
                    // the real INSERT.
                    independentJdbc.update(
                            """
                    INSERT INTO `order`
                        (id, order_no, user_id, total_amount, receiver_name, receiver_phone, receiver_address)
                    VALUES (987654321, ?, 999, 10, 'Fixture', '10000', 'Fixture address')
                    """,
                            order.getOrderNo());
                });
        try {
            assertThatThrownBy(() -> place(BUYER, request(null, false)))
                    .isInstanceOf(DuplicateKeyException.class);
        } finally {
            beforeOrderInsert.remove();
        }
        assertThat(count("`order`")).isEqualTo(1);
        assertThat(count("order_item")).isZero();
        assertThat(countTopic("order-created")).isZero();
        assertThat(links).noneMatch(sql -> sql.endsWith("FOR UPDATE"));
        verify(product).batchQuerySkus(List.of(101L));
        verifyNoInteractions(coupon, member, logistics);
    }

    @Test
    void historicalOrdersWithoutFingerprintCanBeRecoveredButCannotReplayNewPayload() {
        var first = place(BUYER, request(null, false));
        var second = place(BUYER, request(null, false));
        assertThat(first.getId()).isNotEqualTo(second.getId());
        assertThat(fingerprint(first.getId())).isNull();
        checkFailure(() -> recover(BUYER, "absent"), 40010001);
        jdbc.update("UPDATE `order` SET client_request_id=? WHERE id=?", "historic", first.getId());

        assertThat(recover(BUYER, "historic").getId()).isEqualTo(first.getId());
        checkFailure(() -> place(BUYER, request("historic", false)), 40010020);
        assertCreated(2);
        verify(product, times(2)).batchQuerySkus(List.of(101L));
        verifyNoInteractions(coupon, member);
    }

    @Test
    void seckillReplaysThePricedMessageRejectsChangedFingerprintAndRollsBackWritesAsOne() {
        var message = seckill("SECKILL-CHECKOUT", "flash-request", "flash-fingerprint");
        seckillAccept(message);
        seckillAccept(message);
        var stored = recover(BUYER, "flash-request");
        assertThat(stored.getTotalAmount()).isEqualByComparingTo("2.50");
        assertThat(fingerprint(stored.getId())).isEqualTo("flash-fingerprint");
        assertThatThrownBy(
                        () ->
                                seckillAccept(
                                        seckill("SECKILL-CHECKOUT", "flash-request", "changed")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Seckill order number was reused with different data");
        hook.set(
                (sql, after) -> {
                    if (after && sql.startsWith("OutboxMapper.insert INSERT")) {
                        throw new IllegalStateException("seckill fixture rollback");
                    }
                });
        try {
            assertThatThrownBy(
                            () ->
                                    seckillAccept(
                                            seckill("SECKILL-ROLLBACK", "flash-rollback", "fp")))
                    .hasStackTraceContaining("seckill fixture rollback");
        } finally {
            hook.remove();
        }
        assertCreated(1);
        verifyNoInteractions(product, coupon, member);
    }

    @Test
    void pointsAndCouponCallsStayOrderedAndPurePointsWriteThroughOriginalTransaction() {
        var calls = new ArrayList<String>();
        var synchronizationsBeforeUse = new AtomicInteger();
        var request = request("pure-points-transaction", true);
        request.setUsePoints(true);
        request.setPointsToUse(1900);
        when(product.batchQuerySkus(anyList()))
                .thenAnswer(
                        call -> {
                            assertActiveTransaction();
                            calls.add("product");
                            return Result.ok(List.of(sku(101)));
                        });
        var verification = new CouponVerifyVO();
        verification.setValid(true);
        verification.setDiscount(BigDecimal.ONE);
        when(coupon.verify(any()))
                .thenAnswer(
                        call -> {
                            assertActiveTransaction();
                            calls.add("coupon.verify");
                            return Result.ok(verification);
                        });
        when(member.reservePoints(any()))
                .thenAnswer(
                        call -> {
                            assertActiveTransaction();
                            calls.add("member.reserve");
                            assertThat(
                                            independentJdbc.queryForObject(
                                                    "SELECT COUNT(*) FROM `order`", Integer.class))
                                    .isZero();
                            assertThat(
                                            independentJdbc.queryForObject(
                                                    "SELECT COUNT(*) FROM order_item",
                                                    Integer.class))
                                    .isZero();
                            assertThat(
                                            independentJdbc.queryForObject(
                                                    "SELECT COUNT(*) FROM message_outbox WHERE topic='order-created'",
                                                    Integer.class))
                                    .isZero();
                            synchronizationsBeforeUse.set(
                                    TransactionSynchronizationManager.getSynchronizations().size());
                            return Result.ok(reservation(1900));
                        });
        when(coupon.use(any()))
                .thenAnswer(
                        call -> {
                            assertActiveTransaction();
                            calls.add("coupon.use");
                            assertThat(TransactionSynchronizationManager.getSynchronizations())
                                    .hasSize(synchronizationsBeforeUse.get() + 1);
                            return Result.ok();
                        });

        var placed = place(BUYER, request);
        assertThat(placed.getTotalAmount()).isEqualByComparingTo("0.00");
        assertThat(placed.getPointsUsed()).isEqualTo(1900);
        assertThat(calls)
                .containsExactly("product", "coupon.verify", "member.reserve", "coupon.use");
        assertThat(AopUtils.isAopProxy(context.getBean(OrderCheckout.class))).isTrue();
        assertThat(
                        jdbc.queryForObject(
                                "SELECT points_reservation_no FROM `order` WHERE id=?",
                                String.class,
                                placed.getId()))
                .isEqualTo("PR-CHECKOUT");
        var writes =
                links.stream()
                        .filter(
                                sql ->
                                        sql.contains(".insert INSERT")
                                                || sql.contains(
                                                        "OrderMapper.setPointsReservation UPDATE"))
                        .toList();
        assertThat(writes).hasSize(4).allMatch(sql -> sql.startsWith("main|true|"));
        assertThat(writes.stream().map(sql -> sql.split("\\|", 4)[2]).distinct().toList())
                .hasSize(1);
        verify(member)
                .reservePoints(
                        new MemberPointsReserveRequest(
                                BUYER,
                                placed.getOrderNo(),
                                "ORDER_DEDUCTION",
                                1900,
                                "reserve:" + placed.getOrderNo()));
        verify(coupon).use(new CouponUseRequest(901L, placed.getOrderNo()));
        assertCreated(1);
        assertThat(countTopic("coupon-release")).isZero();
    }

    @Test
    void pointsLinkFailureWithoutCouponReleasesReservationAndRollsBackAllWrites() {
        var request = request("points-link-failure", false);
        request.setUsePoints(true);
        request.setPointsToUse(200);
        var response = reservation(200);
        when(member.reservePoints(any())).thenReturn(Result.ok(response));

        var failure = new IllegalStateException("points link fixture failure");
        var attempts = new AtomicInteger();
        String update = "OrderMapper.setPointsReservation UPDATE ";
        hook.set(
                (label, after) -> {
                    if (!after && label.startsWith(update)) {
                        attempts.incrementAndGet();
                        throw failure;
                    }
                });
        try {
            assertThatThrownBy(() -> place(BUYER, request))
                    .satisfies(
                            error ->
                                    assertThat(NestedExceptionUtils.getMostSpecificCause(error))
                                            .isSameAs(failure));
        } finally {
            hook.remove();
        }
        assertThat(attempts).hasValue(1);
        var writes =
                links.stream()
                        .filter(sql -> sql.contains(".insert INSERT") || sql.contains(update))
                        .toList();
        assertThat(writes).allMatch(sql -> sql.startsWith("main|true|"));
        assertThat(writes.stream().map(sql -> sql.split("\\|", 4)[2]).distinct().toList())
                .hasSize(1);
        assertThat(writes)
                .satisfiesExactly(
                        sql -> assertThat(sql).contains("OrderMapper.insert INSERT"),
                        sql -> assertThat(sql).contains("OrderItemMapper.insert INSERT"),
                        sql -> assertThat(sql).contains("OutboxMapper.insert INSERT"),
                        sql -> assertThat(sql).contains(update));

        var reserve = ArgumentCaptor.forClass(MemberPointsReserveRequest.class);
        verify(member).reservePoints(reserve.capture());
        String orderNo = reserve.getValue().getOrderNo();
        assertThat(orderNo).isNotBlank();
        verify(member).releasePoints(any(), any());
        verify(member)
                .releasePoints(
                        response.getReservationNo(),
                        new MemberPointsReservationReleaseRequest(
                                response.getReservationNo(),
                                "ORDER_CREATE_FAILED",
                                "release:" + orderNo + ":ORDER_CREATE_FAILED"));
        verifyNoInteractions(coupon);
        assertCreated(0);
        assertThat(count("message_outbox")).isZero();
    }

    private enum ReleaseOutcome {
        FAILURE_CODE,
        NULL_RESPONSE,
        SUCCESS,
        EXCEPTION
    }

    @ParameterizedTest
    @EnumSource(ReleaseOutcome.class)
    void bodyFailureReleasesPointsThenCommitsCouponCompensationOnSeparateConnection(
            ReleaseOutcome outcome) {
        var request = request("body-failure", true);
        request.setUsePoints(true);
        request.setPointsToUse(200);
        when(member.reservePoints(any())).thenReturn(Result.ok(reservation(200)));
        var orderNo = new AtomicReference<String>();
        when(coupon.use(any()))
                .thenAnswer(
                        call -> {
                            assertThat(TransactionSynchronizationManager.isSynchronizationActive())
                                    .isTrue();
                            orderNo.set(call.<CouponUseRequest>getArgument(0).getOrderNo());
                            return Result.fail(40010007, "coupon fixture failure");
                        });
        when(member.releasePoints(any(), any()))
                .thenAnswer(
                        call ->
                                switch (outcome) {
                                    case FAILURE_CODE -> Result.fail(503, "private release message");
                                    case NULL_RESPONSE -> null;
                                    case SUCCESS -> Result.ok();
                                    case EXCEPTION -> throw new IllegalStateException("points release failed");
                                });

        var logger = (Logger) LoggerFactory.getLogger(OrderCheckoutImpl.class);
        var logs = new ListAppender<ILoggingEvent>();
        logs.start();
        logger.addAppender(logs);
        try {
            assertThatThrownBy(() -> place(BUYER, request))
                    .hasMessage("coupon fixture failure")
                    .isInstanceOfSatisfying(
                            BusinessException.class,
                            ex -> assertThat(ex.getErrorCode().getCode()).isEqualTo(40010007));
        } finally {
            logger.detachAppender(logs);
            logs.stop();
        }
        if (outcome == ReleaseOutcome.SUCCESS) {
            assertThat(logs.list).isEmpty();
        } else {
            assertThat(logs.list).hasSize(1);
            var event = logs.list.get(0);
            assertThat(event.getLevel()).isEqualTo(Level.WARN);
            String fields =
                    "reservationNo=PR-CHECKOUT, orderNo=" + orderNo.get() + ", reason=ORDER_CREATE_FAILED";
            if (outcome == ReleaseOutcome.EXCEPTION) {
                assertThat(event.getFormattedMessage())
                        .isEqualTo("release reserved points failed: " + fields);
                assertThat(event.getThrowableProxy().getMessage()).isEqualTo("points release failed");
            } else {
                String code = outcome == ReleaseOutcome.NULL_RESPONSE ? "null" : "503";
                assertThat(event.getFormattedMessage())
                        .isEqualTo("reserved points release unconfirmed: " + fields + ", code=" + code);
                assertThat(event.getThrowableProxy()).isNull();
            }
        }
        verify(member).releasePoints(any(), any());
        assertCreated(0);
        assertCouponRelease();
        verify(member)
                .releasePoints(
                        "PR-CHECKOUT",
                        new MemberPointsReservationReleaseRequest(
                                "PR-CHECKOUT",
                                "ORDER_CREATE_FAILED",
                                "release:" + orderNo.get() + ":ORDER_CREATE_FAILED"));
        var outboxWrites =
                links.stream().filter(sql -> sql.contains("OutboxMapper.insert INSERT")).toList();
        assertThat(outboxWrites).hasSize(2).allMatch(sql -> sql.startsWith("main|true|"));
        assertThat(outboxWrites.stream().map(sql -> sql.split("\\|", 4)[2]).distinct().toList())
                .hasSize(2);
    }

    @Test
    void couponCompensationFailureKeepsOriginalBusinessError() {
        var used = new AtomicReference<CouponUseRequest>();
        when(coupon.use(any()))
                .thenAnswer(
                        call -> {
                            used.set(call.getArgument(0));
                            return Result.fail(40010007, "original checkout error");
                        });
        var logger = (Logger) LoggerFactory.getLogger(OrderCheckoutImpl.class);
        var logs = new ListAppender<ILoggingEvent>();
        logs.start();
        logger.addAppender(logs);
        var failure = new IllegalStateException("coupon compensation fixture failure");
        var injections = new AtomicInteger();
        var writes = new AtomicInteger();
        hook.set(
                (sql, after) -> {
                    if (!after
                            && sql.startsWith("OutboxMapper.insert INSERT")
                            && writes.incrementAndGet() == 2
                            && used.get() != null) {
                        injections.incrementAndGet();
                        throw failure;
                    }
                });
        try {
            assertThatThrownBy(() -> place(BUYER, request("compensation-failure", true)))
                    .hasMessage("original checkout error")
                    .isInstanceOfSatisfying(
                            BusinessException.class,
                            ex -> assertThat(ex.getErrorCode().getCode()).isEqualTo(40010007));
        } finally {
            hook.remove();
            logger.detachAppender(logs);
            logs.stop();
        }
        assertThat(writes).hasValue(2);
        assertThat(injections).hasValue(1);
        verify(coupon).use(any());
        var use = used.get();
        assertThat(use.getUserCouponId()).isEqualTo(901L);
        assertThat(use.getOrderNo()).isNotBlank();
        var warnings =
                logs.list.stream()
                        .filter(event -> event.getLevel() == Level.WARN)
                        .filter(event -> event.getLoggerName().equals(logger.getName()))
                        .filter(event -> event.getMessage().startsWith("enqueue coupon release "))
                        .toList();
        assertThat(warnings).hasSize(1);
        var warning = warnings.get(0);
        assertThat(warning.getFormattedMessage())
                .isEqualTo(
                        "enqueue coupon release after checkout failure failed: userCouponId="
                                + use.getUserCouponId()
                                + ", orderNo="
                                + use.getOrderNo());
        assertThat(warning.getThrowableProxy())
                .isInstanceOfSatisfying(
                        ThrowableProxy.class,
                        proxy ->
                                assertThat(NestedExceptionUtils.getMostSpecificCause(proxy.getThrowable()))
                                        .isSameAs(failure));
        assertCreated(0);
        assertThat(countTopic("coupon-release")).isZero();
    }

    @Test
    void outerRollbackAfterReturnTriggersCouponButDoesNotRunMethodBodyPointsRelease() {
        var request = request("outer-rollback", true);
        request.setUsePoints(true);
        request.setPointsToUse(200);
        when(member.reservePoints(any())).thenReturn(Result.ok(reservation(200)));
        var transaction =
                new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
        transaction.executeWithoutResult(
                status -> {
                    assertThat(place(BUYER, request).getId()).isNotNull();
                    status.setRollbackOnly();
                });
        assertCreated(0);
        assertCouponRelease();
        assertThat(mockingDetails(member).getInvocations()).hasSize(1);
    }

    private void assertCouponRelease() {
        var captor = ArgumentCaptor.forClass(CouponUseRequest.class);
        verify(coupon).use(captor.capture());
        var use = captor.getValue();
        assertThat(use.getUserCouponId()).isEqualTo(901L);
        assertThat(use.getOrderNo()).isNotBlank();

        assertThat(countTopic("coupon-release")).isEqualTo(1);
        var row =
                jdbc.queryForMap(
                        "SELECT aggregate_type, aggregate_id, payload_json "
                                + "FROM message_outbox WHERE topic='coupon-release'");
        assertThat(row).containsEntry("aggregate_type", "order")
                .containsEntry("aggregate_id", use.getOrderNo());
        var payload = JsonMapper.shared().readTree((String) row.get("payload_json"));
        assertThat(payload.required("userCouponId").asString()).as("userCouponId")
                .isEqualTo(use.getUserCouponId().toString());
        assertThat(payload.required("orderNo").stringValue()).as("orderNo")
                .isEqualTo(use.getOrderNo());
    }

    private void assertCreated(int expected) {
        assertThat(count("`order`")).isEqualTo(expected);
        assertThat(count("order_item")).isEqualTo(expected);
        assertThat(countTopic("order-created")).isEqualTo(expected);
    }

    private String fingerprint(long id) {
        return jdbc.queryForObject(
                "SELECT checkout_fingerprint FROM `order` WHERE id=?", String.class, id);
    }

    private static MemberPointsReserveResponse reservation(int points) {
        var response = new MemberPointsReserveResponse();
        response.setReservationNo("PR-CHECKOUT");
        response.setReservedPoints(points);
        response.setStatus("RESERVED");
        return response;
    }

    private static void assertActiveTransaction() {
        assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
    }

    private static SeckillOrderMessage seckill(
            String orderNo, String requestId, String fingerprint) {
        return new SeckillOrderMessage(
                orderNo,
                requestId,
                fingerprint,
                88L,
                BUYER,
                101L,
                201L,
                77L,
                "Accepted price",
                new BigDecimal("2.50"),
                "Fixture",
                "10000",
                "Fixture address");
    }

    private OrderVO place(Long buyer, CreateOrderRequest request) {
        return context.getBean(OrderCheckout.class).place(buyer, request);
    }

    private OrderVO recover(Long buyer, String requestId) {
        return context.getBean(OrderCheckout.class).recover(buyer, requestId);
    }

    private void seckillAccept(SeckillOrderMessage message) {
        seckill.accept(message);
    }
}

package com.ecommerce.order.baseline;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

import com.ecommerce.common.checkout.CheckoutV2.*;
import com.ecommerce.common.result.Result;
import com.ecommerce.order.checkout.CheckoutRecovery;
import com.ecommerce.order.checkout.RoutedCheckout;
import com.ecommerce.order.client.CheckoutPeers;
import com.ecommerce.order.settlement.CheckoutLedger;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.transaction.*;
import org.springframework.transaction.support.*;
import org.springframework.web.context.request.*;
import org.springframework.web.context.support.GenericWebApplicationContext;

import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;

@ResourceLock("order-phase1-sandbox")
@EnabledIfEnvironmentVariable(named = "ORDER_CHECKOUT_TEST", matches = "1")
class CheckoutV2MySqlTest extends OrderMySqlFixture {
    static void configure(GenericWebApplicationContext ctx) {
        var props = new HashMap<String, Object>();
        props.put("checkout.v2.enabled", "true");
        props.put("spring.datasource.url", ds.getUrl());
        props.put("spring.datasource.username", ds.getUsername());
        props.put("spring.datasource.password", ds.getPassword());
        byte[] key = new byte[32];
        new java.security.SecureRandom().nextBytes(key);
        props.put("checkout.v2.snapshot-key", Base64.getUrlEncoder().encodeToString(key));
        for (var peer : List.of("member", "coupon", "payment"))
            for (var op :
                    List.of("prepare", "abort", "quote", "outcome", "seal", "refund", "legacy"))
                props.put(
                        "checkout.v2.tokens.order-" + peer + "-" + op,
                        UUID.randomUUID().toString());
        for (var peer : List.of("member", "coupon"))
            for (var op : List.of("source", "outcome"))
                props.put(
                        "checkout.v2.tokens." + peer + "-order-" + op,
                        UUID.randomUUID().toString());
        props.put("checkout.v2.tokens.payment-order-source", UUID.randomUUID().toString());
        ctx.getEnvironment()
                .getPropertySources()
                .addFirst(new org.springframework.core.env.MapPropertySource("sandbox", props));
        ctx.registerBean(CheckoutPeers.Member.class, () -> mock(CheckoutPeers.Member.class));
        ctx.registerBean(CheckoutPeers.Coupon.class, () -> mock(CheckoutPeers.Coupon.class));
        ctx.registerBean(CheckoutPeers.Payment.class, () -> mock(CheckoutPeers.Payment.class));
        ctx.registerBean(
                JdbcTemplate.class,
                () ->
                        new JdbcTemplate(ds) {
                            @Override
                            public List<Map<String, Object>> queryForList(
                                    String sql, Object... args) {
                                if (failRepair
                                        && sql.contains("as missing")
                                        && args[0].equals("DRIVE"))
                                    throw new org.springframework.dao.CannotAcquireLockException(
                                            "repair deadlock");
                                return super.queryForList(sql, args);
                            }

                            @Override
                            public int update(String sql, Object... args) {
                                if (failRepair
                                        && sql.contains("insert into checkout_work")
                                        && sql.contains("select i.intent_id"))
                                    throw new org.springframework.dao.CannotAcquireLockException(
                                            "repair deadlock");
                                if (expireBeforeWrite != null && sql.contains(expireBeforeWrite)) {
                                    expireBeforeWrite = null;
                                    jdbc.update(
                                            "update checkout_work set lease_until=now(6)-interval 1"
                                                    + " second where state='RUNNING'");
                                }
                                return super.update(sql, args);
                            }
                        });
        ctx.registerBean(
                TransactionTemplate.class,
                () -> new TransactionTemplate(ctx.getBean(PlatformTransactionManager.class)));
        ctx.registerBean(CheckoutLedger.class);
    }

    @BeforeEach
    void setupCheckout() {
        org.mockito.Mockito.reset(
                context.getBean(CheckoutPeers.Member.class),
                context.getBean(CheckoutPeers.Coupon.class));
        for (String table :
                List.of(
                        "legacy_send",
                        "work",
                        "intent",
                        "route",
                        "outcome",
                        "refund",
                        "refund_request",
                        "inbox")) jdbc.update("delete from checkout_" + table);
        jdbc.update("update checkout_gate set enabled=1");
        var req = new MockHttpServletRequest();
        req.addHeader("X-Checkout-Version", "2");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(req));
    }

    @AfterEach
    void clean() {
        RequestContextHolder.resetRequestAttributes();
    }

    @Test
    void issueCloseAndFence() {
        var v = context.getBean(RoutedCheckout.class);
        var r = request(null, false);
        var a = v.issue(BUYER, "nonce", r);
        assertEquals(a, v.issue(BUYER, "nonce", r));
        assertEquals("ABORT", v.attempt(BUYER, a.clientRequestId(), true).state());
        r.setClientRequestId(a.clientRequestId());
        assertThrows(
                com.ecommerce.common.result.BusinessException.class,
                () -> checkout.place(BUYER, r));
        assertThrows(
                IllegalTransactionStateException.class,
                () ->
                        context.getBean(TransactionTemplate.class)
                                .executeWithoutResult(t -> checkout.place(BUYER, r)));
        assertEquals(0, count("checkout_work"));
    }

    @Test
    void pointsCommitAndCancel() {
        var v = context.getBean(RoutedCheckout.class);
        var r = request(null, false);
        r.setUsePoints(true);
        r.setPointsToUse(200);
        var a = v.issue(BUYER, "nonce", r);
        r.setClientRequestId(a.clientRequestId());
        when(context.getBean(CheckoutPeers.Member.class).prepare(any(), any(), any()))
                .thenAnswer(
                        call -> {
                            assertFalse(
                                    TransactionSynchronizationManager.isActualTransactionActive());
                            assertEquals(1, count("checkout_intent"));
                            Prepare p = call.getArgument(2);
                            return Result.ok(
                                    new Receipt(
                                            p.identity(),
                                            State.HELD,
                                            "OK",
                                            "PR-1",
                                            null,
                                            null,
                                            null,
                                            null));
                        });
        var o = checkout.place(BUYER, r);
        assertEquals(o.getOrderNo(), checkout.place(BUYER, r).getOrderNo());
        assertEquals(1, countTopic("order-created"));
        assertEquals("COMMIT", v.attempt(BUYER, a.clientRequestId(), false).state());
        lifecycle.cancelByBuyer(BUYER, o.getId());
        assertEquals(
                2, jdbc.queryForObject("select revision from checkout_outcome", Integer.class));
    }

    @Test
    void lostPrepareAndBucketStopSealBoth() {
        var v = context.getBean(RoutedCheckout.class);
        var r = request(null, true);
        r.setUsePoints(true);
        r.setPointsToUse(200);
        var a = v.issue(BUYER, "nonce", r);
        r.setClientRequestId(a.clientRequestId());
        var member = context.getBean(CheckoutPeers.Member.class);
        var coupon = context.getBean(CheckoutPeers.Coupon.class);
        when(coupon.quote(any(), any()))
                .thenAnswer(
                        call ->
                                Result.ok(
                                        new Quote(
                                                call.getArgument(1),
                                                11,
                                                "e".repeat(64),
                                                java.math.BigDecimal.ONE,
                                                java.time.Instant.now().plusSeconds(600))));
        doThrow(new IllegalStateException()).when(member).prepare(any(), any(), any());
        assertThrows(
                com.ecommerce.order.checkout.UnknownCheckout.class, () -> checkout.place(BUYER, r));
        assertEquals("OPEN", v.attempt(BUYER, a.clientRequestId(), false).state());
        var gate = context.getBean(com.ecommerce.order.checkout.CheckoutGate.class);
        var gen =
                jdbc.queryForObject(
                        "select generation from checkout_gate where bucket_id=55", Long.class);
        gate.change(55, gen, false, "test");
        assertThrows(
                com.ecommerce.order.checkout.UnknownCheckout.class,
                () -> gate.change(55, gen + 1, true, "test"));
        for (CheckoutPeers peer : List.of(member, coupon)) {
            when(peer.abort(any(), any(), any()))
                    .thenAnswer(
                            call -> {
                                assertFalse(
                                        TransactionSynchronizationManager
                                                .isActualTransactionActive());
                                Abort sent = call.getArgument(2);
                                return Result.ok(
                                        new Receipt(
                                                sent.identity(),
                                                State.ABORTED,
                                                "OK",
                                                "sealed",
                                                null,
                                                null,
                                                null,
                                                sent.decisionVersion()));
                            });
        }
        context.getBean(com.ecommerce.order.checkout.CheckoutRecovery.class).scan();
        assertEquals("ABORT", v.attempt(BUYER, a.clientRequestId(), false).state());
        assertEquals(
                2,
                jdbc.queryForObject(
                        "select count(*) from checkout_work where receipt_hash is not null",
                        Integer.class));
        assertEquals(0, countTopic("order-created"));
        gate.change(55, gen + 1, true, "checked");
    }

    @Test
    void manualBeforeAcceptance() {
        var v = context.getBean(RoutedCheckout.class);
        var r = request(null, false);
        r.setClientRequestId(v.issue(BUYER, "n", r).clientRequestId());
        var order = checkout.place(BUYER, r);
        var no = order.getOrderNo();
        sales.requestManualRefund(
                no, new com.ecommerce.common.dto.ManualRefundCommand("m", "reason", null, false));
        var amount = order.getTotalAmount();
        var evidence =
                new RefundEvidence(
                        "p",
                        "refund",
                        no,
                        BUYER,
                        amount,
                        amount,
                        amount,
                        RefundType.FULL,
                        "SUCCESS",
                        java.time.Instant.now(),
                        List.of(new Association(no + ":m", null, no + ":m", null, "MANUAL")),
                        original(no, "refund", amount, amount, no + ":m", "FULL"));
        sales.verifiedRefund(evidence);
        sales.verifiedRefund(evidence);
        assertEquals(1, count("checkout_refund"));
        assertEquals(
                "MANUAL_FULL_BEFORE_ACCEPT",
                jdbc.queryForObject(
                        "select payload->>'$.target' from checkout_outcome", String.class));
    }

    @Test
    void legacyRouteCommitted() {
        var r = request("old", false);
        var order = checkout.place(BUYER, r);
        assertEquals(order.getId(), checkout.place(BUYER, r).getId());
        assertEquals(
                "CREATED", jdbc.queryForObject("select phase from checkout_route", String.class));
    }

    @Test
    void httpUnknownAndUnauthenticatedSource() throws Exception {
        var r = request(null, false);
        var v = context.getBean(RoutedCheckout.class);
        var a = v.issue(BUYER, "nonce", r);
        r.setClientRequestId(a.clientRequestId());
        for (var req :
                List.of(
                        get("/api/v1/orders/checkout/" + a.clientRequestId()),
                        post("/api/v1/orders")
                                .contentType("application/json")
                                .content(JSON.writeValueAsBytes(r)))) {
            var response = mvc.perform(req.header("X-User-Id", BUYER)).andReturn().getResponse();
            assertEquals(503, response.getStatus());
            assertEquals(503, JSON.readTree(response.getContentAsByteArray()).get("code").asInt());
        }
        var denied = mvc.perform(get("/internal/checkout/v2/sources/x")).andReturn();
        assertEquals(403, mvc.perform(asyncDispatch(denied)).andReturn().getResponse().getStatus());
    }

    @Test
    void outboxFailureRollsBackAndDeletedDriveRebuilds() {
        var v = context.getBean(RoutedCheckout.class);
        var r = request(null, false);
        r.setClientRequestId(v.issue(BUYER, "once", r).clientRequestId());
        hook.set(
                (sql, after) -> {
                    if (after && sql.startsWith("OutboxMapper.insert "))
                        throw new IllegalStateException("rollback");
                });
        try {
            assertThrows(
                    com.ecommerce.order.checkout.UnknownCheckout.class,
                    () -> checkout.place(BUYER, r));
        } finally {
            hook.remove();
        }
        assertEquals(0, count("`order`"));
        assertEquals(0, count("order_item"));
        assertEquals(0, count("checkout_outcome"));
        assertEquals(0, countTopic("order-created"));
        assertEquals(1, jdbc.update("delete from checkout_work where kind='DRIVE'"));
        context.getBean(com.ecommerce.order.checkout.CheckoutRecovery.class).scan();
        assertEquals("COMMIT", v.attempt(BUYER, r.getClientRequestId(), false).state());
        assertEquals(1, countTopic("order-created"));
    }

    private static final String MEMBER_WORK = " where intent_id=? and kind='NOTIFY_MEMBER'";

    private record MemberWork(
            String state,
            String owner,
            long epoch,
            int attempts,
            LocalDateTime leaseUntil,
            LocalDateTime nextAt,
            long targetRevision,
            long ackedRevision,
            String receiptHash) {}

    private MemberWork memberWork(String id) {
        return independentJdbc.queryForObject(
                "select * from checkout_work" + MEMBER_WORK,
                org.springframework.jdbc.core.DataClassRowMapper.newInstance(MemberWork.class),
                id);
    }

    private LocalDateTime databaseNow() {
        return independentJdbc.queryForObject("select now(6)", LocalDateTime.class);
    }

    @Test
    void memberFailureBacksOffCurrentLeaseAndRecovers() {
        verifyMemberFailure(false);
    }

    @Test
    void memberFailurePreservesSuccessorLeaseAndRecovers() {
        verifyMemberFailure(true);
    }

    private void verifyMemberFailure(boolean takeover) {
        var r = request(null, false);
        r.setClientRequestId(
                context.getBean(RoutedCheckout.class).issue(BUYER, "once", r).clientRequestId());
        var order = checkout.place(BUYER, r);
        String id =
                jdbc.queryForObject(
                        "select intent_id from checkout_outcome where order_no=?",
                        String.class,
                        order.getOrderNo());
        var initial = memberWork(id);
        assertEquals("READY", initial.state());
        assertEquals(1, initial.targetRevision());
        assertEquals(0, initial.ackedRevision());
        assertNull(initial.receiptHash());

        var member = context.getBean(CheckoutPeers.Member.class);
        var beforeFailure = new AtomicReference<MemberWork>();
        var failureTime = new AtomicReference<LocalDateTime>();
        when(member.notifyOutcome(any(), any(), any()))
                .thenAnswer(
                        call -> {
                            assertFalse(
                                    TransactionSynchronizationManager.isActualTransactionActive());
                            Outcome sent = call.getArgument(2);
                            assertEquals(id, sent.intentId());
                            var claimed = memberWork(id);
                            assertEquals("RUNNING", claimed.state());
                            assertNotNull(claimed.owner());
                            assertEquals(initial.epoch() + 1, claimed.epoch());
                            assertEquals(initial.attempts() + 1, claimed.attempts());
                            assertTrue(claimed.leaseUntil().isAfter(databaseNow()));
                            if (takeover) {
                                assertEquals(
                                        1,
                                        independentJdbc.update(
                                                """
                                                update checkout_work set owner=?,epoch=epoch+1,
                                                lease_until=now(6)+interval 1 minute,
                                                next_at=now(6)+interval 1 hour
                                                """ + MEMBER_WORK,
                                                UUID.randomUUID().toString(),
                                                id));
                                var successor = memberWork(id);
                                assertNotEquals(claimed.owner(), successor.owner());
                                assertEquals(claimed.epoch() + 1, successor.epoch());
                                beforeFailure.set(successor);
                            } else {
                                beforeFailure.set(claimed);
                            }
                            failureTime.set(databaseNow());
                            throw new IllegalStateException("member unavailable");
                        })
                .thenAnswer(
                        call -> {
                            Outcome sent = call.getArgument(2);
                            return Result.ok(
                                    new Ack(
                                            sent.orderNo(),
                                            sent.intentId(),
                                            sent.userId(),
                                            Asset.POINTS,
                                            sent.revision(),
                                            "receipt"));
                        });

        var scanner = context.getBean(com.ecommerce.order.checkout.CheckoutRecovery.class);
        scanner.scan();
        var afterScan = databaseNow();
        verify(member).notifyOutcome(any(), any(), any());
        var failed = memberWork(id);
        var lease = beforeFailure.get();
        assertNotNull(lease);
        assertEquals(takeover ? "RUNNING" : "READY", failed.state());
        assertEquals(lease.attempts(), failed.attempts());
        assertEquals(initial.targetRevision(), failed.targetRevision());
        assertEquals(initial.ackedRevision(), failed.ackedRevision());
        assertEquals(initial.receiptHash(), failed.receiptHash());
        if (takeover) {
            assertEquals(lease, failed);
        } else {
            int base = 1 << Math.min(lease.attempts(), 9);
            assertFalse(failed.nextAt().isBefore(failureTime.get().plusSeconds(Math.min(300, base))));
            assertFalse(failed.nextAt().isAfter(afterScan.plusSeconds(Math.min(300, base + 2))));
        }

        String dueColumn = takeover ? "lease_until" : "next_at";
        assertEquals(
                1,
                jdbc.update(
                        "update checkout_work set " + dueColumn + "=now(6)-interval 1 second"
                                + MEMBER_WORK,
                        id));
        scanner.scan();
        verify(member, times(2)).notifyOutcome(any(), any(), any());
        var done = memberWork(id);
        assertEquals("DONE", done.state());
        assertEquals(lease.epoch() + 1, done.epoch());
        assertEquals(lease.attempts() + 1, done.attempts());
        assertEquals(initial.targetRevision(), done.targetRevision());
        assertEquals(initial.targetRevision(), done.ackedRevision());
        assertEquals(jdbc.queryForObject("select sha2('receipt',256)", String.class), done.receiptHash());
    }

    @Test
    void olderAckLeavesNewerRevisionPending() {
        var v = context.getBean(RoutedCheckout.class);
        var r = request(null, false);
        r.setClientRequestId(v.issue(BUYER, "once", r).clientRequestId());
        var order = checkout.place(BUYER, r);
        var member = context.getBean(CheckoutPeers.Member.class);
        when(member.notifyOutcome(any(), any(), any()))
                .thenAnswer(
                        call -> {
                            assertFalse(
                                    TransactionSynchronizationManager.isActualTransactionActive());
                            Outcome sent = call.getArgument(2);
                            if (sent.revision() == 1) lifecycle.cancelByBuyer(BUYER, order.getId());
                            return Result.ok(
                                    new Ack(
                                            sent.orderNo(),
                                            sent.intentId(),
                                            sent.userId(),
                                            Asset.POINTS,
                                            sent.revision(),
                                            "receipt"));
                        });
        var scanner = context.getBean(com.ecommerce.order.checkout.CheckoutRecovery.class);
        scanner.scan();
        String query =
                "select concat(state,acked_revision,target_revision) from checkout_work where"
                        + " kind='NOTIFY_MEMBER'";
        assertEquals("READY12", jdbc.queryForObject(query, String.class));
        scanner.scan();
        assertEquals("DONE22", jdbc.queryForObject(query, String.class));
    }

    @Test
    void lostLegacyWriteResponseDemandsPermanentSeal() {
        var r = request("legacy-timeout", false);
        r.setUsePoints(true);
        r.setPointsToUse(200);
        var old = context.getBean(com.ecommerce.order.client.MemberClient.class);
        when(old.reservePoints(any()))
                .thenAnswer(
                        call -> {
                            var template =
                                    new feign.RequestTemplate()
                                            .uri("/api/v1/internal/member/points/reservations");
                            context.getBean(feign.RequestInterceptor.class).apply(template);
                            assertTrue(template.headers().containsKey("X-Checkout-Generation"));
                            assertEquals(
                                    "LEGACY_READY",
                                    independentJdbc.queryForObject(
                                            "select phase from checkout_route", String.class));
                            assertEquals(
                                    1,
                                    independentJdbc.queryForObject(
                                            "select count(*) from checkout_legacy_send",
                                            Integer.class));
                            throw new IllegalStateException("timeout");
                        });
        assertThrows(IllegalStateException.class, () -> checkout.place(BUYER, r));
        assertThrows(
                com.ecommerce.common.result.BusinessException.class,
                () -> checkout.place(BUYER, r));
        jdbc.update("update checkout_route set expires=now(6)");
        var scanner = context.getBean(com.ecommerce.order.checkout.CheckoutRecovery.class);
        var peer = context.getBean(CheckoutPeers.Member.class);
        when(peer.seal(any(), any()))
                .thenAnswer(call -> Result.ok(call.<LegacyCommand>getArgument(1)));
        scanner.scan();
        scanner.scan();
        verify(peer).seal(any(), any());
        assertEquals(
                "FAILED", jdbc.queryForObject("select phase from checkout_route", String.class));
    }

    @Test
    void partialEvidenceIsOrderedAndDeduplicated() {
        var v = context.getBean(RoutedCheckout.class);
        var r = request(null, false);
        r.setClientRequestId(v.issue(BUYER, "once", r).clientRequestId());
        var order = checkout.place(BUYER, r);
        String no = order.getOrderNo();
        paidConsumer.onMessage(payment(no));
        var payments = context.getBean(CheckoutPeers.Payment.class);
        var recovery = context.getBean(com.ecommerce.order.service.RefundRecovery.class);
        List<RefundEvidence> events = new ArrayList<>();
        int cumulative = 0;
        for (int amount : List.of(3, 4, 13)) {
            cumulative += amount;
            String id = "m" + amount;
            var value = java.math.BigDecimal.valueOf(amount);
            sales.requestManualRefund(
                    no,
                    new com.ecommerce.common.dto.ManualRefundCommand(id, "reason", value, false));
            var evidence =
                    new RefundEvidence(
                            "p",
                            id,
                            no,
                            BUYER,
                            order.getTotalAmount(),
                            value,
                            java.math.BigDecimal.valueOf(cumulative),
                            cumulative == 20 ? RefundType.FULL : RefundType.PARTIAL,
                            "SUCCESS",
                            java.time.Instant.now(),
                            List.of(
                                    new Association(
                                            no + ":" + id, null, no + ":" + id, null, "MANUAL")),
                            original(
                                    no,
                                    id,
                                    value,
                                    java.math.BigDecimal.valueOf(cumulative),
                                    no + ":" + id,
                                    cumulative == 20 ? "FULL" : "PARTIAL"));
            events.addFirst(evidence);
            when(payments.refunds(
                            any(),
                            org.mockito.Mockito.eq(no),
                            isNull(),
                            org.mockito.Mockito.eq(100)))
                    .thenReturn(Result.ok(new RefundPage(events, null)));
            recovery.reconcile(no);
            recovery.reconcile(no);
            assertEquals(events.size(), count("checkout_refund"));
        }
        assertEquals(
                "PAID",
                jdbc.queryForObject(
                        "select payload->>'$.target' from checkout_outcome", String.class));
        assertEquals(
                5, jdbc.queryForObject("select revision from checkout_outcome", Integer.class));
    }

    @Test
    void pureCouponZeroAndTechnicalRetry() {
        var v = context.getBean(RoutedCheckout.class);
        var r = request(null, true);
        r.setClientRequestId(v.issue(BUYER, "same", r).clientRequestId());
        var coupons = context.getBean(CheckoutPeers.Coupon.class);
        when(coupons.quote(any(), any()))
                .thenReturn(Result.fail(503, "timeout"))
                .thenAnswer(
                        call ->
                                Result.ok(
                                        new Quote(
                                                call.getArgument(1),
                                                11,
                                                "d".repeat(64),
                                                java.math.BigDecimal.valueOf(20),
                                                java.time.Instant.now().plusSeconds(600))));
        assertThrows(
                com.ecommerce.order.checkout.UnknownCheckout.class, () -> checkout.place(BUYER, r));
        assertEquals("REGISTERED", v.attempt(BUYER, r.getClientRequestId(), false).state());
        assertThrows(
                com.ecommerce.common.result.BusinessException.class,
                () -> checkout.place(BUYER, r));
        assertEquals(
                "ZERO_WITHOUT_POINTS",
                v.attempt(BUYER, r.getClientRequestId(), false).reasonCode());
        verify(coupons, never()).prepare(any(), any(), any());
        assertEquals(0, count("checkout_work"));
    }

    private String original(
            String no,
            String id,
            java.math.BigDecimal amount,
            java.math.BigDecimal total,
            String key,
            String type) {
        return JSON.writeValueAsString(
                new com.ecommerce.common.dto.OrderRefundedMessage(
                        id,
                        no,
                        BUYER,
                        amount,
                        type,
                        "SUCCESS",
                        null,
                        "payment-refund:" + no + ":" + id,
                        null,
                        null,
                        0,
                        total,
                        key));
    }

    @Test
    void reversePageQuarantinesUnmappedSuccess() {
        var payments = context.getBean(CheckoutPeers.Payment.class);
        var amount = java.math.BigDecimal.ONE;
        var evidence =
                new RefundEvidence(
                        "p",
                        "unmatched",
                        "absent",
                        BUYER,
                        amount,
                        amount,
                        amount,
                        RefundType.FULL,
                        "SUCCESS",
                        java.time.Instant.now(),
                        List.of(new Association("request", null, "request", null, "MANUAL")),
                        "{}");
        when(payments.refunds(any(), isNull(), isNull(), org.mockito.Mockito.eq(100)))
                .thenReturn(Result.ok(new RefundPage(List.of(evidence), null)));
        var recovery = context.getBean(com.ecommerce.order.service.RefundRecovery.class);
        recovery.reversePage();
        recovery.reversePage();
        assertEquals(1, count("checkout_payment_gap"));
        assertEquals(0, count("checkout_refund"));
    }

    static String expireBeforeWrite;

    @Test
    void invalidCouponCannotPoisonNonce() {
        var v = context.getBean(RoutedCheckout.class);
        var r = request(null, false);
        r.setUserCouponId(0L);
        assertThrows(RuntimeException.class, () -> v.issue(BUYER, "bad", r));
        assertEquals(0, count("checkout_route"));
    }

    @Test
    void legacyCancelSurvivesRefund() throws Exception {
        var o = checkout.place(BUYER, request("legacy-coupon", true));
        lifecycle.cancelByBuyer(BUYER, o.getId());
        sales.finish(
                new com.ecommerce.common.dto.OrderRefundedMessage(
                        "R",
                        o.getOrderNo(),
                        BUYER,
                        o.getTotalAmount(),
                        "FULL",
                        "SUCCESS",
                        null,
                        "compensation-refund:" + o.getOrderNo()));
        assertEquals(com.ecommerce.common.constant.OrderStatus.REFUNDED, status(o.getId()));
        var driver = context.getBean("checkoutDriver");
        Outcome proof =
                org.springframework.test.util.ReflectionTestUtils.invokeMethod(
                        driver, "outcome", o.getOrderNo());
        assertTrue(proof.cancelledOnce() && proof.releaseCoupon());
        assertEquals(901L, proof.userCouponId());
    }

    @Test
    void expiredAckAfterFence() {
        var r = request(null, false);
        r.setClientRequestId(
                context.getBean(RoutedCheckout.class).issue(BUYER, "once", r).clientRequestId());
        checkout.place(BUYER, r);
        when(context.getBean(CheckoutPeers.Member.class).notifyOutcome(any(), any(), any()))
                .thenAnswer(
                        call -> {
                            Outcome sent = call.getArgument(2);
                            return Result.ok(
                                    new Ack(
                                            sent.orderNo(),
                                            sent.intentId(),
                                            BUYER,
                                            Asset.POINTS,
                                            sent.revision(),
                                            "ok"));
                        });
        expireBeforeWrite = "update checkout_work set state=if";
        context.getBean(com.ecommerce.order.checkout.CheckoutRecovery.class).scan();
        assertEquals(
                0,
                jdbc.queryForObject(
                        "select acked_revision from checkout_work where kind='NOTIFY_MEMBER'",
                        Integer.class));
    }

    @Test
    void startupGuardRequired() {
        assertThrows(
                IllegalStateException.class,
                () -> com.ecommerce.order.checkout.CheckoutStartupGuard.verify(jdbc, false));
    }

    @Test
    void repairPoisonedRegistration() {
        var v = context.getBean(RoutedCheckout.class);
        var a = v.issue(BUYER, "seed", request(null, false));
        jdbc.update("update checkout_route set user_coupon_id=0,expires=now(6)");
        context.getBean(com.ecommerce.order.checkout.CheckoutRecovery.class).scan();
        assertEquals("INVALID_COUPON", v.attempt(BUYER, a.clientRequestId(), false).reasonCode());
        assertEquals(0, count("checkout_work"));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void compensationRequiresOriginalPrefix(boolean accepted) {
        var r = request(null, false);
        r.setClientRequestId(
                context.getBean(RoutedCheckout.class).issue(BUYER, "once", r).clientRequestId());
        var o = checkout.place(BUYER, r);
        String no = o.getOrderNo();
        if (accepted) {
            paidConsumer.onMessage(payment(no));
            paidConsumer.onMessage(
                    new com.ecommerce.common.dto.OrderPaidMessage(no, CANCELLED, null));
        } else {
            lifecycle.cancelByBuyer(BUYER, o.getId());
            paidConsumer.onMessage(payment(no));
        }
        var amount = o.getTotalAmount();
        var a = new Association(no, null, null, null, "COMPENSATION");
        for (String key : List.of(no, "compensation-refund:" + no)) {
            var m =
                    new com.ecommerce.common.dto.OrderRefundedMessage(
                            "R", no, BUYER, amount, "FULL", "SUCCESS", null, key);
            m.setCumulativeRefundAmount(amount);
            var e =
                    new RefundEvidence(
                            "P",
                            "R",
                            no,
                            BUYER,
                            amount,
                            amount,
                            amount,
                            RefundType.FULL,
                            "SUCCESS",
                            java.time.Instant.now(),
                            List.of(a),
                            JSON.writeValueAsString(m));
            if (key.equals(no)) assertThrows(RuntimeException.class, () -> sales.verifiedRefund(e));
            else {
                sales.verifiedRefund(e);
                sales.verifiedRefund(e);
            }
        }
        assertEquals(1, count("checkout_refund"));
        assertEquals(com.ecommerce.common.constant.OrderStatus.REFUNDED, status(o.getId()));
        assertEquals(
                accepted ? "CANCELLED_AFTER_PAY" : "CANCELLED_UNPAID",
                jdbc.queryForObject(
                        "select payload->>'$.target' from checkout_outcome", String.class));
    }

    @Test
    void expiredRejectionCannotAbort() {
        var r = request(null, false);
        r.setUsePoints(true);
        r.setPointsToUse(200);
        var v = context.getBean(RoutedCheckout.class);
        r.setClientRequestId(v.issue(BUYER, "once", r).clientRequestId());
        when(context.getBean(CheckoutPeers.Member.class).prepare(any(), any(), any()))
                .thenAnswer(
                        call -> {
                            Prepare sent = call.getArgument(2);
                            return Result.ok(
                                    new Receipt(
                                            sent.identity(),
                                            State.REJECTED,
                                            "POINTS_INSUFFICIENT",
                                            null,
                                            null,
                                            null,
                                            null,
                                            null));
                        });
        expireBeforeWrite = "update checkout_work set state='DONE'";
        assertThrows(
                com.ecommerce.order.checkout.UnknownCheckout.class, () -> checkout.place(BUYER, r));
        assertEquals("OPEN", v.attempt(BUYER, r.getClientRequestId(), false).state());
        assertEquals(1, count("checkout_work"));
    }

    @Test
    void missingBarrierDisallowsStartup() {
        context.getBean(TransactionTemplate.class)
                .executeWithoutResult(
                        t -> {
                            jdbc.update("delete from checkout_gate where bucket_id=55");
                            assertThrows(
                                    IllegalStateException.class,
                                    () ->
                                            com.ecommerce.order.checkout.CheckoutStartupGuard
                                                    .verify(jdbc, true));
                            t.setRollbackOnly();
                        });
    }

    static boolean failRepair;

    @Test
    void lostRouteBlocksRestart() {
        var r = request(null, false);
        r.setClientRequestId(
                context.getBean(RoutedCheckout.class).issue(BUYER, "lost", r).clientRequestId());
        checkout.place(BUYER, r);
        jdbc.update("delete from checkout_route");
        assertThrows(
                IllegalStateException.class,
                () -> com.ecommerce.order.checkout.CheckoutStartupGuard.verify(jdbc, true));
    }

    @Test
    void missingPaymentSourceCredentialBlocksRestart() {
        try (var app =
                new org.springframework.context.annotation.AnnotationConfigApplicationContext()) {
            var env = new org.springframework.mock.env.MockEnvironment();
            var sandbox = (org.springframework.core.env.MapPropertySource)
                    context.getEnvironment().getPropertySources().get("sandbox");
            String missing = "checkout.v2.tokens.payment-order-source";
            assertTrue(sandbox.containsProperty(missing));
            sandbox.getSource().forEach((key, value) -> {
                if (!key.equals(missing)) env.setProperty(key, value.toString());
            });
            assertNull(env.getProperty(missing));
            app.setEnvironment(env);
            app.registerBean(JdbcTemplate.class, () -> jdbc);
            app.register(com.ecommerce.order.checkout.CheckoutStartupGuard.class);
            var failure = assertThrows(org.springframework.beans.BeansException.class, app::refresh);
            var cause = assertInstanceOf(IllegalStateException.class, failure.getMostSpecificCause());
            assertEquals("Invalid or reused checkout credential: payment-order-source", cause.getMessage());
        }
    }

    @Test
    void missingAbortCredentialBlocksRestart() {
        try (var app =
                new org.springframework.context.annotation.AnnotationConfigApplicationContext()) {
            app.setEnvironment(context.getEnvironment());
            app.registerBean(JdbcTemplate.class, () -> jdbc);
            app.register(com.ecommerce.order.checkout.CheckoutStartupGuard.class);
            var props = app.getEnvironment().getPropertySources();
            props.addFirst(
                    new org.springframework.core.env.MapPropertySource(
                            "bad", Map.of("checkout.v2.tokens.order-member-abort", "")));
            try {
                assertThrows(org.springframework.beans.BeansException.class, app::refresh);
            } finally {
                props.remove("bad");
            }
        }
    }

    @Test
    void expiredRoutesAdvanceAndWrapAfterShortPage() {
        var checkout = context.getBean(RoutedCheckout.class);
        // Keep cursor state local to this test across all three scans.
        var scanner = context.getAutowireCapableBeanFactory().createBean(CheckoutRecovery.class);
        for (int i = 0; i < 102; i++)
            checkout.issue(BUYER, "page-" + i, request(null, false));

        var keys =
                jdbc.queryForList(
                        "select order_no from checkout_route order by order_no", String.class);
        assertEquals(102, keys.size());
        assertEquals(0, jdbc.queryForObject("select count(*) from checkout_intent", Integer.class));
        assertExpiryPage(keys, 0, Set.copyOf(keys));

        jdbc.update(
                """
update checkout_route set expires=if(order_no=?,now(6)+interval 1 day,now(6)-interval 1 day)
""",
                keys.getFirst());
        scanner.scan();
        assertExpiryPage(keys, 1, Set.of(keys.getFirst(), keys.getLast()));

        // The newly expired first key is behind the cursor until the short page resets it.
        assertEquals(
                1,
                jdbc.update(
                        "update checkout_route set expires=now(6)-interval 1 day where order_no=?",
                        keys.getFirst()));
        scanner.scan();
        assertExpiryPage(keys, 2, Set.of(keys.getFirst()));

        scanner.scan();
        assertExpiryPage(keys, 3, Set.of());
    }

    private void assertExpiryPage(List<String> keys, int round, Set<String> registered) {
        var rows =
                jdbc.queryForList(
                        """
select r.order_no, r.phase, i.intent_id, i.order_no as intent_order_no, i.decision, i.reason_code
from checkout_route r left join checkout_intent i on i.intent_id=r.intent_id
order by r.order_no
""");
        assertEquals(keys.size(), rows.size(), "scan " + round);
        for (int i = 0; i < keys.size(); i++) {
            var key = keys.get(i);
            var row = rows.get(i);
            var message = "scan " + round + " K" + (i + 1) + " " + key;
            assertEquals(key, row.get("order_no"), message);
            if (registered.contains(key)) {
                assertEquals("REGISTERED", row.get("phase"), message);
                assertNull(row.get("intent_id"), message);
            } else {
                assertEquals("CLOSED", row.get("phase"), message);
                assertEquals(key, row.get("intent_order_no"), message);
                assertEquals("ABORT", row.get("decision"), message);
                assertEquals("EXPIRED", row.get("reason_code"), message);
            }
        }
    }

    @Test
    void repairFailureCannotSkipExpiry() {
        var v = context.getBean(RoutedCheckout.class);
        var a = v.issue(BUYER, "expire", request(null, false));
        jdbc.update("update checkout_route set expires=now(6)");
        failRepair = true;
        try {
            context.getBean(com.ecommerce.order.checkout.CheckoutRecovery.class).scan();
        } finally {
            failRepair = false;
        }
        assertEquals("ABORT", v.attempt(BUYER, a.clientRequestId(), false).state());
    }

    @Test
    void rejectWrongOriginalKey() {
        var r = request(null, false);
        r.setClientRequestId(
                context.getBean(RoutedCheckout.class).issue(BUYER, "manual", r).clientRequestId());
        var o = checkout.place(BUYER, r);
        var no = o.getOrderNo();
        sales.requestManualRefund(
                no, new com.ecommerce.common.dto.ManualRefundCommand("m", "reason", null, false));
        var amount = o.getTotalAmount();
        var e =
                new RefundEvidence(
                        "p",
                        "refund",
                        no,
                        BUYER,
                        amount,
                        amount,
                        amount,
                        RefundType.FULL,
                        "SUCCESS",
                        java.time.Instant.now(),
                        List.of(new Association(no + ":m", null, no + ":m", null, "MANUAL")),
                        original(no, "refund", amount, amount, no + ":m", "FULL")
                                .replace("payment-refund:" + no + ":refund", no + ":m"));
        assertThrows(RuntimeException.class, () -> sales.verifiedRefund(e));
        assertEquals(0, count("checkout_refund"));
        var valid = new RefundEvidence(e.paymentNo(),e.refundNo(),no,BUYER,amount,amount,amount,
                e.refundType(),e.refundStatus(),e.occurredAt(),e.associations(),
                original(no, "refund", amount, amount, no + ":m", "FULL"));
        sales.verifiedRefund(valid);
        assertThrows(IllegalStateException.class, () -> sales.verifiedRefund(e));
        assertEquals(1, count("checkout_refund"));
    }

    @Test
    void missingWorkBeyondFirstPageIsRebuilt() {
        jdbc.update(
                """
                insert into checkout_intent(intent_id,order_no,decision,required_mask)
                with recursive n(i) as (select 1 union all select i+1 from n where i<201)
                select lpad(i,4,'0'),concat('order',i),'ABORT',1 from n
                """);
        var scanner = context.getBean(com.ecommerce.order.checkout.CheckoutRecovery.class);
        for (int i = 0; i < 3; i++) {
            org.springframework.test.util.ReflectionTestUtils.invokeMethod(scanner, "decisions");
        }
        assertEquals(201, count("checkout_work"));
    }

    @Test
    void decisionsRebuildMissingCouponNotificationsAtOutcomeRevision() {
        jdbc.update(
                """
                insert into checkout_outcome(order_no,intent_id,revision,payload) values
                ('order1','integer',3,'{"userCouponId":12}'),
                ('order2','string',5,'{"userCouponId":"13"}'),
                ('order3','missing',7,'{}'),
                ('order4','null',9,'{"userCouponId":null}'),
                ('order5','boolean',11,'{"userCouponId":true}'),
                ('order6','existing',13,'{"userCouponId":14}')
                """);
        jdbc.update(
                """
                insert into checkout_work(intent_id,kind,state,target_revision,acked_revision,epoch)
                values ('existing','NOTIFY_COUPON','DONE',8,8,4)
                """);

        var expected =
                List.of(
                        "boolean NOTIFY_MEMBER READY 11 0 0",
                        "existing NOTIFY_COUPON DONE 8 8 4",
                        "existing NOTIFY_MEMBER READY 13 0 0",
                        "integer NOTIFY_COUPON READY 3 0 0",
                        "integer NOTIFY_MEMBER READY 3 0 0",
                        "missing NOTIFY_MEMBER READY 7 0 0",
                        "null NOTIFY_MEMBER READY 9 0 0",
                        "string NOTIFY_COUPON READY 5 0 0",
                        "string NOTIFY_MEMBER READY 5 0 0");
        var scanner = context.getBean(CheckoutRecovery.class);
        for (int scan = 1; scan <= 2; scan++) {
            org.springframework.test.util.ReflectionTestUtils.invokeMethod(scanner, "decisions");
            var actual =
                    jdbc.queryForList(
                            """
                            select concat_ws(' ',intent_id,kind,state,target_revision,acked_revision,epoch)
                            from checkout_work order by intent_id,kind
                            """,
                            String.class);
            assertEquals(expected, actual, "decisions scan " + scan);
        }
    }
}

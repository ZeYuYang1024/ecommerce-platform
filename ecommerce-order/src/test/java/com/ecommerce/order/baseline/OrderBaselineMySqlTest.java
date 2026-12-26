package com.ecommerce.order.baseline;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import com.ecommerce.common.dto.ManualRefundCommand;
import com.ecommerce.common.dto.OrderRefundedMessage;
import com.ecommerce.common.dto.SeckillOrderMessage;
import com.ecommerce.order.fulfillment.OrderFulfillment;
import com.ecommerce.order.internalapi.OrderInternalApi;
import com.ecommerce.order.query.BuyerOrderDetails;
import com.ecommerce.order.query.OrderQueries;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.springframework.aop.support.AopUtils;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicInteger;

@Execution(ExecutionMode.SAME_THREAD)
@ResourceLock("order-phase1-sandbox")
@EnabledIfEnvironmentVariable(named = "ORDER_PHASE1_MYSQL_PORT", matches = ".+")
class OrderBaselineMySqlTest extends OrderMySqlFixture {
    @Test
    void queryBeansAreUniqueAndReadsDoNotStartTransactions() throws Exception {
        eq(context.getBeansOfType(OrderQueries.class).size(), 1, "buyer query bean");
        eq(
                context.getBeansOfType(OrderQueries.Management.class).size(),
                1,
                "management query bean");
        eq(context.getBeansOfType(BuyerOrderDetails.class).size(), 1, "buyer details bean");
        eq(context.getBeansOfType(OrderInternalApi.class).size(), 1, "internal API bean");
        require(
                context.getBean(OrderQueries.class)
                        == context.getBean(OrderQueries.Management.class),
                "both query interfaces use the same implementation");
        require(
                !AopUtils.isAopProxy(context.getBean(OrderQueries.class))
                        && !AopUtils.isAopProxy(context.getBean(OrderInternalApi.class)),
                "read capabilities have no proxy");
        mvc.perform(get("/api/v1/orders").header("X-User-Id", BUYER))
                .andExpect(result -> eq(result.getResponse().getStatus(), 200, "buyer list HTTP"));
        mvc.perform(
                        get("/api/v1/internal/orders/no/MISSING")
                                .param("userId", String.valueOf(BUYER)))
                .andExpect(
                        result ->
                                eq(result.getResponse().getStatus(), 200, "internal missing HTTP"));
        require(
                links.size() >= 2
                        && links.stream().allMatch(link -> link.split("\\|", 3)[1].equals("false")),
                "standalone reads use no transaction: " + links);
    }

    @Test
    void paymentWinsAgainstBuyerCancellation() throws Exception {
        seed(LONG_ID, "PAY-CANCEL", PENDING, CREATED);
        var r =
                race(
                        () -> paidConsumer.onMessage(payment("PAY-CANCEL")),
                        s -> s.contains("OrderMapper.update "),
                        () -> orders.cancelOrder(BUYER, LONG_ID),
                        s -> s.contains("OrderMapper.update "));
        eq(r.winner(), null, "payment");
        eq(business(r.loser()), 40010002, "cancel loser");
        eq(status(LONG_ID), PAID, "paid status");
        eq(countTopic("recommendation-signal"), 1, "recommendation");
        eq(countTopic("order-cancelled"), 0, "no cancel");
        require(
                links.stream()
                        .anyMatch(
                                x ->
                                        x.startsWith("race-winner|false|")
                                                && x.contains("OrderMapper.selectList")
                                                && !x.contains("FOR UPDATE")),
                "pre-read out of transaction");
        require(
                links.stream()
                        .anyMatch(
                                x -> x.startsWith("race-winner|true|") && x.contains("FOR UPDATE")),
                "locked read in transaction");
        assertStored("recommendation-signal");
    }

    @Test
    void expiryWinsAndCompensatesLatePayment() throws Exception {
        seed(LONG_ID, "PAY-EXPIRE", PENDING, CREATED);
        var r =
                race(
                        () -> orders.expirePendingOrder(LONG_ID),
                        s -> s.contains("OrderMapper.update "),
                        () -> paidConsumer.onMessage(payment("PAY-EXPIRE")),
                        s -> s.contains("FOR UPDATE"));
        eq(r.winner(), null, "expiry");
        eq(r.loser(), null, "late payout processing");
        eq(status(LONG_ID), CANCELLED, "cancelled");
        eq(countTopic("order-cancelled"), 1, "cancel event");
        eq(countTopic("order-refund-required"), 1, "compensation");
        assertStored("order-cancelled");
        assertStored("order-refund-required");
    }

    @Test
    void claimWinsAgainstAfterSaleApplication() throws Exception {
        seed(LONG_ID, "CLAIM-APPLY", PAID, CREATED);
        var r =
                race(
                        () -> context.getBean(OrderFulfillment.Claims.class).claim(LONG_ID, "SHIP-A", 800L, true),
                        s -> s.contains("ShippingClaimMapper.claim "),
                        () -> sales.apply(BUYER, "CLAIM-APPLY", "fixture"),
                        s -> s.contains("FOR UPDATE"));
        eq(r.winner(), null, "claim");
        eq(business(r.loser()), 40010010, "sale");
        eq(count("order_shipping_claim"), 1, "claim rows");
        eq(count("order_after_sale"), 0, "case rows");
        eq(count("message_outbox"), 0, "events");
    }

    @Test
    void manualRefundWinsAgainstClaim() throws Exception {
        seed(LONG_ID, "CLAIM-MANUAL", PAID, CREATED);
        var r =
                race(
                        () ->
                                sales.requestManualRefund(
                                        "CLAIM-MANUAL",
                                        new ManualRefundCommand("m-01", "fixture", null, false)),
                        s -> s.contains("OutboxMapper.insert "),
                        () -> context.getBean(OrderFulfillment.Claims.class).claim(LONG_ID, "SHIP-M", 800L, true),
                        s -> s.contains("FOR UPDATE"));
        eq(r.winner(), null, "manual refund");
        eq(business(r.loser()), 40010013, "claim rejected");
        eq(key(LONG_ID), "CLAIM-MANUAL:m-01", "manual key");
        eq(count("order_shipping_claim"), 0, "claim rows");
        eq(countTopic("after-sale-refund-requested"), 1, "refund request");
        assertStored("after-sale-refund-requested");
    }

    @Test
    void checkoutCommitsAndRollsBackAllThreeWrites() throws Exception {
        var success = orders.createOrder(BUYER, request("ok-01", false));
        eq(count("`order`"), 1, "orders");
        eq(count("order_item"), 1, "items");
        eq(countTopic("order-created"), 1, "event");
        eq(success.getItems().size(), 0, "first response");
        hook.set(
                (s, a) -> {
                    if (a && s.contains("OutboxMapper.insert "))
                        throw new IllegalStateException("probe abort after all three INSERTs");
                });
        try {
            Throwable abort = failure(() -> orders.createOrder(BUYER, request("fail-01", false)));
            require(abort != null, "injected failure");
            Throwable cause = abort;
            while (cause.getCause() != null) cause = cause.getCause();
            require(
                    cause instanceof IllegalStateException
                            && cause.getMessage().equals("probe abort after all three INSERTs"),
                    "observed cause=" + abort + " / " + cause);
        } finally {
            hook.remove();
        }
        eq(count("`order`"), 1, "rollback orders");
        eq(count("order_item"), 1, "rollback items");
        eq(countTopic("order-created"), 1, "rollback event");
        assertStored("order-created");
    }

    @Test
    void manualRefundRejectionCommitsOnce() throws Exception {
        seed(LONG_ID, "MANUAL-REJECT", PAID, CREATED);
        for (int i = 0; i < 2; i++)
            checkFailure(
                    () ->
                            sales.requestManualRefund(
                                    "MANUAL-REJECT",
                                    new ManualRefundCommand(
                                            "same", "fixture", new BigDecimal("999.00"), false)),
                    40010023);
        eq(countTopic("manual-refund-rejected"), 1, "one rejection");
        eq(
                scalar("SELECT status FROM message_outbox WHERE topic='manual-refund-rejected'"),
                2,
                "already SENT");
        eq(sales.manualRefundState("MANUAL-REJECT", "same"), "REJECTED", "query state");
        eq(key(LONG_ID), null, "no reservation key");
        assertStored("manual-refund-rejected");
    }

    @Test
    void couponReleaseCommitsInRequiresNew() throws Exception {
        couponMode.set(1);
        checkFailure(() -> orders.createOrder(BUYER, request("coupon-fail", true)), 40010007);
        eq(count("`order`"), 0, "rollback orders");
        eq(count("order_item"), 0, "rollback items");
        eq(countTopic("order-created"), 0, "rollback outbox");
        eq(countTopic("coupon-release"), 1, "release committed");
        var connections =
                links.stream()
                        .filter(x -> x.contains("OutboxMapper.insert "))
                        .map(x -> x.split("\\|")[2])
                        .distinct()
                        .toList();
        require(
                connections.size() == 2,
                "checkout and callback use distinct connections " + connections);
        require(
                links.stream()
                        .filter(x -> x.contains("OutboxMapper.insert "))
                        .allMatch(x -> x.startsWith("main|true|")),
                "both actual transactions");
        assertStored("coupon-release");
    }

    @Test
    void paymentPreReadsBeforeTransactionalLock() throws Exception {
        seed(LONG_ID, "PRE-READ", PENDING, CREATED);
        paidConsumer.onMessage(payment("PRE-READ"));
        eq(status(LONG_ID), PAID, "state");
        var before =
                links.stream()
                        .filter(
                                x ->
                                        x.contains("OrderMapper.selectList ")
                                                && !x.contains("FOR UPDATE"))
                        .findFirst()
                        .orElseThrow();
        var after =
                links.stream()
                        .filter(
                                x ->
                                        x.contains("OrderMapper.selectList ")
                                                && x.contains("FOR UPDATE"))
                        .findFirst()
                        .orElseThrow();
        require(
                before.startsWith("main|false|")
                        && after.startsWith("main|true|")
                        && links.indexOf(before) < links.indexOf(after),
                "read then lock");
    }

    @Test
    void expiryAppliesIndependentTransactions() throws Exception {
        seed(LONG_ID, "EXPIRE-FIRST", PENDING, CREATED);
        seed(LONG_ID + 1, "EXPIRE-SECOND", PENDING, CREATED.plusSeconds(1));
        AtomicInteger updates = new AtomicInteger();
        hook.set(
                (s, a) -> {
                    if (!a && s.contains("OutboxMapper.insert ") && updates.getAndIncrement() == 0)
                        throw new IllegalStateException("first order only");
                });
        try {
            job.closeExpiredOrders();
        } finally {
            hook.remove();
        }
        eq(status(LONG_ID), PENDING, "first rolled back");
        eq(status(LONG_ID + 1), CANCELLED, "second independently committed");
        eq(countTopic("order-cancelled"), 1, "second only");
        require(
                links.stream()
                        .anyMatch(
                                x ->
                                        x.startsWith("main|false|")
                                                && x.contains("OrderMapper.findExpiredPending")),
                "outside scan");
    }

    @Test
    void buyerStatusReconcilesShippingEvidence() throws Exception {
        seed(LONG_ID, "EVIDENCE", PAID, CREATED);
        jdbc.update(
                "INSERT INTO order_shipping_claim(order_id,shipping_no,shipping_id,managed,expires_at) VALUES(?,'EVIDENCE-A',801,TRUE,?)",
                LONG_ID,
                CREATED);
        logisticsMode.set(2);
        require(
                failure(() -> sales.buyerStatus(BUYER, "EVIDENCE"))
                        instanceof IllegalStateException,
                "evidence unavailable propagates");
        eq(count("order_shipping_claim"), 1, "failure keeps claim");
        eq(warehouseWrites.get(), 0, "no remote cancel on missing evidence");
        logisticsMode.set(0);
        require(sales.buyerStatus(BUYER, "EVIDENCE").canApply(), "sale eligible after cleanup");
        eq(count("order_shipping_claim"), 0, "expired claim deleted");
        eq(warehouseWrites.get(), 1, "warehouse cancel invoked");
        require(
                links.stream()
                        .anyMatch(
                                x ->
                                        x.startsWith("main|false|")
                                                && x.contains(
                                                        "ShippingClaimMapper.releaseExpired")),
                "delete with no outer tx");
        jdbc.update(
                "INSERT INTO order_shipping_claim(order_id,shipping_no,shipping_id,managed,expires_at) VALUES(?,'EVIDENCE-B',802,TRUE,?)",
                LONG_ID,
                CREATED);
        stockMode.set(1);
        require(
                !sales.buyerStatus(BUYER, "EVIDENCE").canApply(),
                "warehouse shipped conservatively blocks sale");
        eq(
                scalar("SELECT COUNT(*) FROM order_shipping_claim WHERE expires_at IS NULL"),
                1,
                "confirmed evidence");
    }

    @Test
    void buyerCancellationWinsAndCompensatesLatePayment() throws Exception {
        seed(LONG_ID, "CANCEL-WINS", PENDING, CREATED);
        var r =
                race(
                        () -> orders.cancelOrder(BUYER, LONG_ID),
                        s -> s.contains("OrderMapper.update "),
                        () -> paidConsumer.onMessage(payment("CANCEL-WINS")),
                        s -> s.contains("FOR UPDATE"));
        eq(r.winner(), null, "cancel");
        eq(r.loser(), null, "late payment");
        eq(status(LONG_ID), CANCELLED, "state");
        eq(countTopic("order-cancelled"), 1, "cancel");
        eq(countTopic("order-refund-required"), 1, "late compensation");
        eq(countTopic("recommendation-signal"), 0, "not paid");
    }

    @Test
    void paymentWinsAgainstExpiry() throws Exception {
        seed(LONG_ID, "PAY-WINS", PENDING, CREATED);
        var r =
                race(
                        () -> paidConsumer.onMessage(payment("PAY-WINS")),
                        s -> s.contains("OrderMapper.update "),
                        () -> orders.expirePendingOrder(LONG_ID),
                        s -> s.contains("OrderMapper.update "));
        eq(r.winner(), null, "paid");
        eq(r.loser(), null, "expiry no-op");
        eq(status(LONG_ID), PAID, "state");
        eq(countTopic("order-cancelled"), 0, "not cancelled");
    }

    @Test
    void afterSaleApplicationWinsAgainstClaim() throws Exception {
        seed(LONG_ID, "APPLY-WINS", PAID, CREATED);
        var r =
                race(
                        () -> sales.apply(BUYER, "APPLY-WINS", "fixture"),
                        s -> s.contains("AfterSaleMapper.insert "),
                        () -> context.getBean(OrderFulfillment.Claims.class).claim(LONG_ID, "SHIP-LATE", 800L, true),
                        s -> s.contains("FOR UPDATE"));
        eq(r.winner(), null, "after sale");
        eq(business(r.loser()), 40010013, "claim blocked");
        eq(count("order_shipping_claim"), 0, "no claim");
        eq(count("order_after_sale"), 1, "case exists");
    }

    @Test
    void claimWinsAgainstManualRefund() throws Exception {
        seed(LONG_ID, "MANUAL-LATE", PAID, CREATED);
        var r =
                race(
                        () -> context.getBean(OrderFulfillment.Claims.class).claim(LONG_ID, "SHIP-EARLY", 800L, true),
                        s -> s.contains("ShippingClaimMapper.claim "),
                        () ->
                                sales.requestManualRefund(
                                        "MANUAL-LATE",
                                        new ManualRefundCommand("late", "fixture", null, false)),
                        s -> s.contains("FOR UPDATE"));
        eq(r.winner(), null, "shipping");
        eq(business(r.loser()), 40010023, "manual rejected");
        eq(count("order_shipping_claim"), 1, "one claim");
        eq(countTopic("manual-refund-rejected"), 1, "durable rejection");
    }

    @Test
    void checkoutAndInternalSnapshotsMatchGolden() throws Exception {
        String req = JSON.writeValueAsString(request("gold-01", false));
        String a = http("checkout-first", json(u(post("/api/v1/orders")), req), 200, 200);
        String b = http("checkout-replay", json(u(post("/api/v1/orders")), req), 200, 200);
        String c = http("checkout-recover", u(get("/api/v1/orders/checkout/gold-01")), 200, 200);
        eq(JSON.readTree(a).get("data").get("items").size(), 0, "first details");
        eq(JSON.readTree(b).get("data").get("items").size(), 1, "repeat details");
        eq(JSON.readTree(c).get("data").get("items").size(), 1, "recover details");
        var first = JSON.readTree(a).get("data");
        var details = JSON.readTree(c).get("data");
        eq(
                details.get("createdAt"),
                first.get("createdAt"),
                "checkout recovery retains creation time");
        var format = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
        eq(
                LocalDateTime.parse(first.get("paymentExpiresAt").asText(), format),
                LocalDateTime.parse(first.get("createdAt").asText(), format).plusMinutes(30),
                "payment window");
        eq(countTopic("order-created"), 1, "no repeated creation");
        String no = JSON.readTree(a).get("data").get("orderNo").stringValue();
        http("buyer-order", u(get("/api/v1/orders/no/{no}", no)), 200, 200);
        http("buyer-summary", u(get("/api/v1/orders/summaries")), 200, 200);
        http(
                "payment-projection",
                get("/api/v1/internal/orders/no/{no}", no).param("userId", Long.toString(BUYER)),
                200,
                200);
        http("member-projection", get("/api/v1/internal/orders/no/{no}/member", no), 200, 200);
        http(
                "payment-other-buyer",
                get("/api/v1/internal/orders/no/{no}", no).param("userId", "42"),
                200,
                404);
        var m =
                new SeckillOrderMessage(
                        "SECKILL-GOLD",
                        "gold-seckill",
                        "fixture-digest",
                        88L,
                        BUYER,
                        101L,
                        201L,
                        MERCHANT,
                        "Fixture",
                        new BigDecimal("10"),
                        "Fixture",
                        "10000",
                        "Fixture address");
        seckill.accept(m);
        seckill.accept(m);
        http("seckill-recover", u(get("/api/v1/orders/checkout/gold-seckill")), 200, 200);
        long id =
                jdbc.queryForObject(
                        "SELECT id FROM `order` WHERE order_no='SECKILL-GOLD'", Long.class);
        orders.cancelOrder(BUYER, id);
        eq(countTopic("seckill-stock-release"), 1, "one seckill release");
        assertStored("seckill-stock-release");
    }

    @Test
    void merchantAndReconciliationProjectionsMatchGolden() throws Exception {
        seed(LONG_ID, "MIXED-HISTORY", 3, CREATED);
        item(LONG_ID, "MIXED-HISTORY", 102, 202, null, false, LONG_ID + 102);
        item(LONG_ID, "MIXED-HISTORY", 103, 203, 88L, true, LONG_ID + 103);
        http(
                "ship-mixed-history",
                get("/api/v1/internal/orders/{id}/shipping-snapshot", LONG_ID),
                200,
                200);
        http(
                "review-eligible",
                get("/api/v1/internal/orders/{id}/review-eligible", LONG_ID)
                        .param("userId", Long.toString(BUYER))
                        .param("spuId", "201"),
                200,
                200);
        http(
                "review-wrong-buyer",
                get("/api/v1/internal/orders/{id}/review-eligible", LONG_ID)
                        .param("userId", "42")
                        .param("spuId", "201"),
                200,
                200);
        http(
                "merchant-mixed",
                get("/api/v1/admin/merchant/orders").header("X-Merchant-Id", MERCHANT),
                200,
                200);
        http(
                "merchant-ownership-mixed",
                get("/api/v1/internal/orders/merchant/owns-entire-order")
                        .param("merchantId", Long.toString(MERCHANT))
                        .param("orderNo", "MIXED-HISTORY"),
                200,
                200);
        http(
                "order-recon",
                get("/api/v1/admin/orders/recon")
                        .param("start", "2025-01-02T00:00:00")
                        .param("end", "2025-01-03T00:00:00"),
                200,
                200);
        http(
                "order-recon-bad-date",
                get("/api/v1/admin/orders/recon").param("start", "bad").param("end", ""),
                200,
                400);
        http(
                "batch-recon",
                json(
                        post("/api/v1/internal/orders/reconciliation"),
                        "[\"MIXED-HISTORY\",\"missing\"]"),
                200,
                200);
        http(
                "batch-recon-empty",
                json(post("/api/v1/internal/orders/reconciliation"), "[]"),
                200,
                400);
        logisticsMode.set(1);
        http("buyer-list-summary-failure", u(get("/api/v1/orders")), 200, 200);
        logisticsMode.set(0);
        http("tracking-no-shipment", u(get("/api/v1/orders/no/MIXED-HISTORY/logistics")), 200, 404);
        logisticsMode.set(4);
        http(
                "tracking-transport-error",
                u(get("/api/v1/orders/no/MIXED-HISTORY/logistics")),
                500,
                500);
    }

    @Test
    void afterSaleAndOutboxMatchGolden() throws Exception {
        seed(LONG_ID, "CASE-ORDER", PAID, CREATED);
        http("case-none", u(get("/api/v1/orders/no/CASE-ORDER/after-sale")), 200, 200);
        var body =
                http(
                        "case-apply",
                        json(
                                u(post("/api/v1/orders/no/CASE-ORDER/after-sale")),
                                "{\"reason\":\"fixture refund\"}"),
                        200,
                        200);
        long id = Long.parseLong(JSON.readTree(body).get("data").get("id").stringValue());
        http("case-buyer", u(get("/api/v1/orders/no/CASE-ORDER/after-sale")), 200, 200);
        http("case-page", get("/api/v1/admin/orders/after-sales"), 200, 200);
        http(
                "case-approve",
                json(
                        put("/api/v1/admin/orders/after-sales/{id}/review", id),
                        "{\"approved\":true}"),
                200,
                200);
        var f =
                new OrderRefundedMessage(
                        "F-01",
                        "CASE-ORDER",
                        BUYER,
                        new BigDecimal("20"),
                        "FULL",
                        "FAILED",
                        CREATED,
                        null);
        f.setAfterSaleId(id);
        f.setRefundAttempt(1);
        f.setFailureReason("fixture failure");
        sales.finish(f);
        http("case-failed", u(get("/api/v1/orders/no/CASE-ORDER/after-sale")), 200, 200);
        http(
                "case-retry",
                post("/api/v1/admin/orders/after-sales/{id}/retry", id)
                        .header("X-User-Type", "platform_admin"),
                200,
                200);
        var done =
                new OrderRefundedMessage(
                        "R-01",
                        "CASE-ORDER",
                        BUYER,
                        new BigDecimal("20"),
                        "FULL",
                        "SUCCESS",
                        CREATED,
                        null);
        done.setAfterSaleId(id);
        done.setRefundAttempt(2);
        sales.finish(done);
        eq(countTopic("after-sale-stock-release"), 1, "refund release");
        http("case-final", u(get("/api/v1/orders/no/CASE-ORDER/after-sale")), 200, 200);
        seed(LONG_ID + 1, "MANUAL-GOLD", PAID, CREATED);
        http(
                "manual-refund-reject",
                json(
                        post("/api/v1/internal/orders/MANUAL-GOLD/manual-refunds"),
                        "{\"requestId\":\"deny\",\"reason\":\"fixture\",\"amount\":99,\"afterShipment\":false}"),
                200,
                40010023);
        http(
                "manual-refund-state",
                get("/api/v1/internal/orders/MANUAL-GOLD/manual-refunds/deny"),
                200,
                200);
        fulfill.advance(LONG_ID + 1, false, true);
        eq(countTopic("order-stock-consumed"), 1, "fulfillment stock consumption");
        http("outbox-list", get("/api/v1/admin/orders/outbox"), 200, 200);
        http(
                "outbox-summary",
                get("/api/v1/admin/orders/outbox/summary").param("status", "2"),
                200,
                200);
        http(
                "outbox-batch-invalid",
                json(post("/api/v1/admin/orders/outbox/retry-batch"), "{\"limit\":5,\"status\":2}"),
                400,
                400);
        http(
                "outbox-retry-none",
                json(post("/api/v1/admin/orders/outbox/retry"), "{\"messageId\":999}"),
                200,
                200);
        http(
                "outbox-retry-batch",
                json(
                        post("/api/v1/admin/orders/outbox/retry-batch"),
                        "{\"limit\":5,\"topic\":\"order-stock-consumed\"}"),
                200,
                200);
        assertStored("after-sale-stock-release");
        assertStored("order-stock-consumed");
    }

    @Test
    void publisherWireMatchesGolden() throws Exception {
        long id = 100;
        for (String topic : MQ_TOPICS) {
            var sample = golden.read("mq/" + topic);
            jdbc.update(
                    """
                    INSERT INTO message_outbox (id,aggregate_type,aggregate_id,topic,payload_json,status,next_retry_at)
                    VALUES(?,?,?,?,?,?,?)
                    """,
                    id++,
                    sample.get("aggregateType").asText(),
                    sample.get("aggregateId").asText(),
                    topic,
                    sample.get("payload").toString(),
                    sample.get("status").intValue(),
                    CREATED);
        }
        var messages = new TreeMap<String, String>();
        var producer = mock(org.apache.rocketmq.client.producer.DefaultMQProducer.class);
        when(producer.getSendMsgTimeout()).thenReturn(3000);
        when(producer.send(any(org.apache.rocketmq.common.message.Message.class), anyLong()))
                .thenAnswer(
                        call -> {
                            org.apache.rocketmq.common.message.Message message =
                                    call.getArgument(0);
                            messages.put(
                                    message.getTopic(),
                                    new String(
                                            message.getBody(),
                                            java.nio.charset.StandardCharsets.UTF_8));
                            var ack = new org.apache.rocketmq.client.producer.SendResult();
                            ack.setSendStatus(
                                    org.apache.rocketmq.client.producer.SendStatus.SEND_OK);
                            return ack;
                        });
        var template = new org.apache.rocketmq.spring.core.RocketMQTemplate();
        template.setProducer(producer);
        template.setMessageConverter(
                new org.apache.rocketmq.spring.support.RocketMQMessageConverter()
                        .getMessageConverter());
        new com.ecommerce.order.outbox.OrderOutboxPublisher(
                        actualOutbox, template, actualMapper, 50)
                .publishPending();
        for (var entry : messages.entrySet()) {
            golden.assertExact(
                    golden.read("mq/" + entry.getKey()).get("wire"),
                    golden.parse(entry.getValue()),
                    entry.getKey());
        }
        eq(messages.size(), 9, "expected broker handoffs to producer test double");
        require(!messages.containsKey("manual-refund-rejected"), "rejection memo must not publish");
        eq(
                scalar("SELECT COUNT(*) FROM message_outbox WHERE status=2"),
                10,
                "nine acknowledgements plus memo SENT");
    }

    @Test
    void buyerDetailsAndTrackingPreserveAuthorizationAndFailureCodes() throws Exception {
        seed(LONG_ID, "TRACKABLE", PAID, CREATED);
        logisticsMode.set(5);
        var tracking =
                response(u(get("/api/v1/orders/no/TRACKABLE/logistics")), 200, 200).get("data");
        eq(tracking.get("shippingNo").asText(), "SHIP-801", "tracking shipment");
        eq(tracking.get("trackingNo").asText(), "TRACK-801", "tracking number");

        response(get("/api/v1/orders/{id}", LONG_ID).header("X-User-Id", 42), 200, 40010007);
        response(u(get("/api/v1/orders/{id}", 888)), 200, 40010001);
        response(get("/api/v1/orders/no/TRACKABLE").header("X-User-Id", 42), 200, 40010001);
        response(get("/api/v1/internal/orders/no/ABSENT").param("userId", "55"), 200, 404);
    }

    @Test
    void orderPagesAndReconciliationPreserveTimeBoundsAndSoftDeletion() throws Exception {
        seed(LONG_ID, "EARLIEST", PAID, CREATED);
        seed(LONG_ID + 1, "LATEST", PAID, CREATED.plusHours(1));
        seed(LONG_ID + 2, "DELETED", PAID, CREATED.plusHours(2));
        jdbc.update("UPDATE `order` SET deleted=1 WHERE id=?", LONG_ID + 2);
        var page =
                response(u(get("/api/v1/orders").param("size", "1").param("status", "1")), 200, 200)
                        .get("data");
        eq(page.get("total").asText(), "2", "soft-deleted order excluded");
        require(
                page.get("total").isString() && page.get("current").isString(),
                "page fields remain strings");
        eq(page.get("records").get(0).get("orderNo").asText(), "LATEST", "descending order");
        var boundary =
                response(
                                get("/api/v1/admin/orders/recon")
                                        .param("start", CREATED.toString())
                                        .param("end", CREATED.toString()),
                                200,
                                200)
                        .get("data");
        eq(boundary.size(), 1, "BETWEEN includes both endpoints");
        eq(boundary.get(0).get("orderNo").asText(), "EARLIEST", "boundary row");
        var open =
                response(
                                get("/api/v1/admin/orders/recon")
                                        .param("start", CREATED.plusHours(1).toString())
                                        .param("end", ""),
                                200,
                                200)
                        .get("data");
        eq(open.size(), 2, "single supplied endpoint does not filter");
        eq(open.get(0).get("orderNo").asText(), "EARLIEST", "ascending reconciliation");
        response(get("/api/v1/internal/orders/{id}/shipping-snapshot", LONG_ID + 2), 200, 404);
    }

    @Test
    void merchantAndShippingUseDifferentRulesForRecordedPlatformAndHistoricalSku()
            throws Exception {
        seed(LONG_ID, "WHOLE-MERCHANT", 3, CREATED);
        eq(
                response(
                                get("/api/v1/internal/orders/merchant/owns-entire-order")
                                        .param("merchantId", "77")
                                        .param("orderNo", "WHOLE-MERCHANT"),
                                200,
                                200)
                        .get("data")
                        .asBoolean(),
                true,
                "entire merchant order");
        var numbers =
                response(
                                get("/api/v1/internal/orders/merchant/order-nos")
                                        .param("merchantId", "77"),
                                200,
                                200)
                        .get("data");
        eq(numbers.get(0).asText(), "WHOLE-MERCHANT", "finance includes entire merchant order");

        item(LONG_ID, "WHOLE-MERCHANT", 102, 202, null, true, LONG_ID + 102);
        item(LONG_ID, "WHOLE-MERCHANT", 103, 203, null, false, LONG_ID + 103);
        var snapshot =
                response(get("/api/v1/internal/orders/{id}/shipping-snapshot", LONG_ID), 200, 200)
                        .get("data");
        var shippingMerchants = new HashMap<String, tools.jackson.databind.JsonNode>();
        snapshot.get("items")
                .forEach(
                        row ->
                                shippingMerchants.put(
                                        row.get("skuId").asText(), row.get("merchantId")));
        require(shippingMerchants.get("102").isNull(), "recorded platform ownership preserved");
        eq(shippingMerchants.get("103").asText(), "77", "legacy snapshot resolves by SKU");
        var list =
                response(
                                get("/api/v1/admin/merchant/orders")
                                        .header("X-Merchant-Id", MERCHANT),
                                200,
                                200)
                        .get("data")
                        .get("records")
                        .get(0);
        eq(
                list.get("items").size(),
                1,
                "merchant uses SPU compatibility, not snapshot SKU enrichment");
        eq(list.get("items").get(0).get("skuId").asText(), "101", "authorized visible item");
        require(
                list.get("receiverPhone").isNull() && !list.get("merchantManaged").asBoolean(),
                "mixed order masking");
        require(
                links.stream()
                        .anyMatch(
                                sql ->
                                        sql.contains("merchant_scope_recorded = ?")
                                                && sql.contains("spu_id IN")),
                "legacy merchant SQL actually executed");
        eq(
                response(
                                get("/api/v1/internal/orders/{id}/review-eligible", LONG_ID)
                                        .param("userId", "55")
                                        .param("spuId", "999"),
                                200,
                                200)
                        .get("data")
                        .asBoolean(),
                false,
                "SPU not present");
        jdbc.update("UPDATE `order` SET status=1 WHERE id=?", LONG_ID);
        eq(
                response(
                                get("/api/v1/internal/orders/{id}/review-eligible", LONG_ID)
                                        .param("userId", "55")
                                        .param("spuId", "201"),
                                200,
                                200)
                        .get("data")
                        .asBoolean(),
                false,
                "only completed orders can be reviewed");
    }

    private static tools.jackson.databind.JsonNode response(
            MockHttpServletRequestBuilder request, int status, int code) throws Exception {
        var result = mvc.perform(request).andReturn().getResponse();
        eq(result.getStatus(), status, "HTTP status");
        var body = golden.parse(result.getContentAsString(java.nio.charset.StandardCharsets.UTF_8));
        eq(body.get("code").intValue(), code, "business code");
        return body;
    }

    private static final List<String> MQ_TOPICS =
            List.of(
                    "after-sale-refund-requested",
                    "after-sale-stock-release",
                    "coupon-release",
                    "manual-refund-rejected",
                    "order-cancelled",
                    "order-created",
                    "order-refund-required",
                    "order-stock-consumed",
                    "recommendation-signal",
                    "seckill-stock-release");

    private static void assertStored(String topic) {
        var sample = golden.read("mq/" + topic);
        var rows =
                jdbc.queryForList(
                        """
                SELECT aggregate_type, aggregate_id, status, payload_json
                FROM message_outbox WHERE topic=?
                """,
                        topic);
        eq(rows.size(), 1, topic + " stored rows");
        var row = rows.getFirst();
        eq(
                row.get("aggregate_type"),
                sample.get("aggregateType").asText(),
                topic + " aggregate type");
        eq(row.get("aggregate_id"), sample.get("aggregateId").asText(), topic + " aggregate id");
        eq(row.get("status"), sample.get("status").intValue(), topic + " state");
        golden.assertMatch(
                sample.get("payload"), golden.parse(row.get("payload_json").toString()), topic);
    }

    @Test
    void mvcRegistersExactlyTheBaselineRoutes() throws Exception {
        var registered = new TreeSet<String>();
        var mappings = context.getBean(RequestMappingHandlerMapping.class).getHandlerMethods();
        mappings.forEach(
                (route, handler) -> {
                    if (!handler.getBeanType()
                            .getPackageName()
                            .equals("com.ecommerce.order.controller")) return;
                    for (var method : route.getMethodsCondition().getMethods()) {
                        for (String path : route.getPatternValues()) {
                            require(
                                    registered.add(method + " " + path),
                                    "duplicate route " + method + " " + path);
                        }
                    }
                });
        eq(registered, new TreeSet<>(GoldenJson.lines("routes.txt")), "HTTP method/path set");
    }
}

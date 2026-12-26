package com.ecommerce.order.baseline;

import static com.ecommerce.common.constant.OrderStatus.CANCELLED;
import static com.ecommerce.common.constant.OrderStatus.PAID;
import static com.ecommerce.common.constant.OrderStatus.PENDING;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import com.ecommerce.common.dto.CheckoutCartLine;
import com.ecommerce.common.result.Result;
import com.ecommerce.order.client.CartClient;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import tools.jackson.databind.JsonNode;

import java.time.LocalDateTime;
import java.util.List;
import java.util.stream.Stream;

@EnabledIfEnvironmentVariable(named = "ORDER_PHASE1_MYSQL_PORT", matches = ".+")
@Execution(ExecutionMode.SAME_THREAD)
@ResourceLock("order-phase1-sandbox")
class OrderHttpBehaviorMySqlTest extends OrderMySqlFixture {
    private static final String CLAIM = "/api/v1/internal/orders/{id}/shipping-claim";
    private static final String EXPIRED =
            "/api/v1/admin/orders/{id}/shipping-claims/release-expired";
    private static final String COMPENSATION =
            "/api/v1/admin/orders/{id}/compensation-refund/retry";
    private static final String MANUAL = "/api/v1/internal/orders/{orderNo}/manual-refunds";
    private static final String ORDER_NO = "HTTP-CONTRACT";

    @Test
    void claimBindsManagedShippingAndKeepsPendingOrderRejection() throws Exception {
        seed(LONG_ID, ORDER_NO, PAID, CREATED);
        seed(LONG_ID + 1, "PENDING", PENDING, CREATED);
        body(put(CLAIM, LONG_ID + 1).param("shippingNo", "REJECTED"), 200, 40010005);
        assertThat(claimRows()).isZero();

        body(
                put(CLAIM, LONG_ID)
                        .param("shippingNo", "MANAGED")
                        .param("shippingId", "801")
                        .param("managed", "true"),
                200,
                200);
        var row =
                independentJdbc.queryForMap(
                        "SELECT order_id, shipping_id, managed, expires_at FROM"
                            + " order_shipping_claim WHERE shipping_no='MANAGED'");
        assertThat(row)
                .containsEntry("order_id", LONG_ID)
                .containsEntry("shipping_id", 801L)
                .containsEntry("managed", true);
        assertThat(row.get("expires_at")).isNotNull();

        seed(LONG_ID + 2, "DEFAULT-CLAIM", PAID, CREATED);
        body(put(CLAIM, LONG_ID + 2).param("shippingNo", "DEFAULT"), 200, 200);
        assertThat(
                        independentJdbc.queryForMap(
                                "SELECT shipping_id, managed FROM order_shipping_claim WHERE"
                                    + " shipping_no='DEFAULT'"))
                .containsEntry("shipping_id", null)
                .containsEntry("managed", false);
        assertThat(count("message_outbox")).isZero();
    }

    @Test
    void confirmAndUnconfirmedReleaseUseCompositeKeyAndKeepConfirmedRows() throws Exception {
        seed(LONG_ID, ORDER_NO, PAID, CREATED);
        seed(LONG_ID + 1, "OTHER", PAID, CREATED);
        insertClaim(LONG_ID, "SHARED", true, CREATED);
        insertClaim(LONG_ID + 1, "SHARED", true, CREATED);
        insertClaim(LONG_ID, "UNCONFIRMED", false, CREATED);

        body(put(CLAIM + "/confirm", LONG_ID), 400, 400);
        assertThat(expiry(LONG_ID, "SHARED")).isEqualTo(CREATED);
        body(put(CLAIM + "/confirm", LONG_ID).param("shippingNo", "SHARED"), 200, 200);
        assertThat(expiry(LONG_ID, "SHARED")).isNull();
        assertThat(expiry(LONG_ID + 1, "SHARED")).isEqualTo(CREATED);

        body(delete(CLAIM, LONG_ID), 400, 400);
        body(delete(CLAIM, LONG_ID).param("shippingNo", "SHARED"), 200, 200);
        assertThat(claimRows()).isEqualTo(3);
        body(delete(CLAIM, LONG_ID).param("shippingNo", "UNCONFIRMED"), 200, 200);
        assertThat(claimRows()).isEqualTo(2);
        assertThat(count("message_outbox")).isZero();
    }

    @Test
    void cancelledReleaseKeepsOriginalManagedOnlyPredicate() throws Exception {
        seed(LONG_ID, ORDER_NO, PAID, CREATED);
        insertClaim(LONG_ID, "MANAGED", true, null);
        insertClaim(LONG_ID, "UNMANAGED", false, CREATED);
        body(delete(CLAIM + "/cancelled", LONG_ID), 400, 400);
        body(delete(CLAIM + "/cancelled", LONG_ID).param("shippingNo", "UNMANAGED"), 200, 200);
        assertThat(claimRows()).isEqualTo(2);
        body(delete(CLAIM + "/cancelled", LONG_ID).param("shippingNo", "MANAGED"), 200, 200);
        assertThat(claimRows()).isEqualTo(1);
        assertThat(expiry(LONG_ID, "UNMANAGED")).isEqualTo(CREATED);
        assertThat(status(LONG_ID)).isEqualTo(PAID);
    }

    @Test
    void releaseExpiredKeepsPlatformRoleWarehouseEvidenceAndCount() throws Exception {
        seed(LONG_ID, ORDER_NO, PAID, CREATED);
        insertClaim(LONG_ID, "EXPIRED", true, CREATED);
        body(post(EXPIRED, LONG_ID).header("X-User-Type", "merchant"), 200, 40010007);
        assertThat(claimRows()).isEqualTo(1);
        assertThat(evidenceCalls).isEmpty();
        var reply = body(post(EXPIRED, LONG_ID).header("X-User-Type", "platform_admin"), 200, 200);
        assertThat(reply.get("data").isIntegralNumber()).isTrue();
        assertThat(reply.get("data").intValue()).isEqualTo(1);
        assertThat(evidenceCalls).containsExactly("logistics:false", "warehouse:false");
        assertThat(warehouseWrites.get()).isEqualTo(1);
        assertThat(claimRows()).isZero();

        insertClaim(LONG_ID, "CONFIRMED", true, null);
        stockMode.set(1);
        body(post(EXPIRED, LONG_ID).header("X-User-Type", "platform_admin"), 200, 40010025);
        assertThat(claimRows()).isEqualTo(1);
        assertThat(expiry(LONG_ID, "CONFIRMED")).isNull();
        assertThat(count("message_outbox")).isZero();
    }

    @Test
    void compensationRetryKeepsRoleAndReplaysExistingRefundFlag() throws Exception {
        seed(LONG_ID, ORDER_NO, CANCELLED, CREATED);
        body(post(COMPENSATION, LONG_ID).header("X-User-Type", "merchant"), 200, 40010007);
        body(post(COMPENSATION, LONG_ID).header("X-User-Type", "super_admin"), 200, 40010019);
        assertThat(count("message_outbox")).isZero();

        jdbc.update("UPDATE `order` SET payment_refund_required=TRUE WHERE id=?", LONG_ID);
        body(post(COMPENSATION, LONG_ID).header("X-User-Type", "super_admin"), 200, 200);
        assertThat(status(LONG_ID)).isEqualTo(CANCELLED);
        assertThat(
                        independentJdbc.queryForObject(
                                "SELECT payment_refund_required FROM `order` WHERE id=?",
                                Boolean.class,
                                LONG_ID))
                .isTrue();
        var event = event("order-refund-required");
        assertThat(event.get("orderNo").asText()).isEqualTo(ORDER_NO);
        assertThat(event.get("replay").booleanValue()).isTrue();
    }

    @Test
    void buyerCancelBindsIdentityAndCommitsOneCancellation() throws Exception {
        seed(LONG_ID, ORDER_NO, PENDING, CREATED);
        var path = "/api/v1/orders/{id}/cancel";
        body(put(path, LONG_ID).header("X-User-Id", BUYER + 1), 200, 40010007);
        assertThat(status(LONG_ID)).isEqualTo(PENDING);
        assertThat(count("message_outbox")).isZero();

        body(u(put(path, LONG_ID)), 200, 200);
        body(u(put(path, LONG_ID)), 200, 40010002);
        assertThat(status(LONG_ID)).isEqualTo(CANCELLED);
        assertThat(event("order-cancelled").get("orderNo").asText()).isEqualTo(ORDER_NO);
    }

    @Test
    void platformListAndStatusUpdateBindDefaultsAndPreserveStateAndPageTypes() throws Exception {
        seed(LONG_ID, ORDER_NO, PENDING, CREATED);
        seed(LONG_ID + 1, "LATEST", PAID, CREATED.plusHours(1));
        var page = body(get("/api/v1/admin/orders"), 200, 200).get("data");
        assertThat(page.get("current").asText()).isEqualTo("1");
        assertThat(page.get("size").asText()).isEqualTo("10");
        assertThat(page.get("total").isString()).isTrue();
        assertThat(page.get("records").get(0).get("id").asText())
                .isEqualTo(Long.toString(LONG_ID + 1));
        var filtered =
                body(get("/api/v1/admin/orders").param("status", "0").param("size", "1"), 200, 200)
                        .get("data");
        assertThat(filtered.get("total").asText()).isEqualTo("1");
        assertThat(filtered.get("records").get(0).get("orderNo").asText()).isEqualTo(ORDER_NO);

        var path = "/api/v1/admin/orders/{id}/status";
        body(json(put(path, LONG_ID), "{\"status\":2}"), 400, 400);
        assertThat(status(LONG_ID)).isEqualTo(PENDING);
        assertThat(count("message_outbox")).isZero();
        body(json(put(path, LONG_ID), "{\"status\":4}"), 200, 200);
        assertThat(status(LONG_ID)).isEqualTo(CANCELLED);
        assertThat(event("order-cancelled").get("orderNo").asText()).isEqualTo(ORDER_NO);
    }

    @Test
    void cartCleanupBindsLineSnapshotAndRejectsWrongBuyer() throws Exception {
        seed(LONG_ID, ORDER_NO, PAID, CREATED);
        var cart = context.getBean(CartClient.class);
        var eligible = List.of(new CheckoutCartLine(101L, 2, "first", 9L));
        when(cart.removePurchased(BUYER, LONG_ID, eligible)).thenReturn(Result.ok());
        var path = "/api/v1/orders/no/{orderNo}/cart-cleanup";
        var lines =
                """
                {"lines":[{"skuId":"101","quantity":5,"lineId":"first","addedCount":"9"},
                          {"skuId":"101","quantity":2,"lineId":"second","addedCount":"11"}]}
                """;
        body(json(post(path, ORDER_NO).header("X-User-Id", BUYER + 1), lines), 200, 40010001);
        body(json(u(post(path, ORDER_NO)), lines), 200, 200);
        verify(cart).removePurchased(BUYER, LONG_ID, eligible);
        assertThat(status(LONG_ID)).isEqualTo(PAID);
        assertThat(count("message_outbox")).isZero();
    }

    @Test
    void buyerDetailAndManualRefundShowPersistedDataAndUnknownKey() throws Exception {
        seed(LONG_ID, ORDER_NO, PAID, CREATED);
        var details = body(u(get("/api/v1/orders/{id}", LONG_ID)), 200, 200).get("data");
        assertThat(details.get("id").isString()).isTrue();
        assertThat(details.get("id").asText()).isEqualTo(Long.toString(LONG_ID));
        assertThat(details.get("items").get(0).get("skuId").asText()).isEqualTo("101");
        var path = MANUAL + "/{requestId}";
        assertThat(body(get(path, ORDER_NO, "manual-http"), 200, 200).get("data").asText())
                .isEqualTo("UNKNOWN");
        body(
                json(
                        post(MANUAL, ORDER_NO),
                        "{\"requestId\":\"manual-http\",\"reason\":\"fixture\",\"amount\":5.00,\"afterShipment\":false}"),
                200,
                200);
        assertThat(body(get(path, ORDER_NO, "manual-http"), 200, 200).get("data").asText())
                .isEqualTo("PENDING");
        assertThat(
                        independentJdbc.queryForObject(
                                "SELECT manual_refund_key FROM `order` WHERE id=?",
                                String.class,
                                LONG_ID))
                .isEqualTo(ORDER_NO + ":manual-http");
        assertThat(countTopic("after-sale-refund-requested")).isEqualTo(1);

        hook.set(
                (sql, after) -> {
                    if (!after && sql.startsWith("OutboxMapper.selectList ")) {
                        throw new DataAccessResourceFailureException("fixture refund state read");
                    }
                });
        try {
            var failure = body(get(path, ORDER_NO, "manual-http"), 500, 500);
            assertThat(failure.get("message").asText()).isEqualTo("Internal server error");
        } finally {
            hook.remove();
        }
        assertThat(countTopic("after-sale-refund-requested")).isEqualTo(1);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("additionalErrorCases")
    void returnsExistingErrorEnvelope(
            String route, MockHttpServletRequestBuilder request, int status, int code)
            throws Exception {
        var error = body(request, status, code);
        assertThat(error.get("message").asText()).as(route).isNotBlank();
        assertThat(count("message_outbox")).isZero();
    }

    private static Stream<Arguments> additionalErrorCases() {
        return Stream.of(
                Arguments.of(
                        "platform list invalid page",
                        get("/api/v1/admin/orders").param("page", "bad"),
                        500,
                        500),
                Arguments.of(
                        "platform cases invalid status",
                        get("/api/v1/admin/orders/after-sales").param("status", "bad"),
                        500,
                        500),
                Arguments.of(
                        "merchant orders missing scope",
                        get("/api/v1/admin/merchant/orders"),
                        400,
                        400),
                Arguments.of(
                        "merchant cases missing scope",
                        get("/api/v1/admin/merchant/orders/after-sales"),
                        400,
                        400),
                Arguments.of(
                        "outbox summary invalid status",
                        get("/api/v1/admin/orders/outbox/summary").param("status", "bad"),
                        500,
                        500),
                Arguments.of(
                        "member snapshot missing order",
                        get("/api/v1/internal/orders/no/ABSENT/member"),
                        200,
                        404),
                Arguments.of(
                        "merchant order numbers missing scope",
                        get("/api/v1/internal/orders/merchant/order-nos"),
                        400,
                        400),
                Arguments.of(
                        "merchant ownership missing order number",
                        get("/api/v1/internal/orders/merchant/owns-entire-order")
                                .param("merchantId", "77"),
                        400,
                        400),
                Arguments.of("buyer list missing buyer", get("/api/v1/orders"), 400, 400),
                Arguments.of(
                        "buyer summaries missing buyer", get("/api/v1/orders/summaries"), 400, 400),
                Arguments.of(
                        "checkout recovery missing order",
                        u(get("/api/v1/orders/checkout/absent")),
                        200,
                        40010001),
                Arguments.of(
                        "after-sales retry wrong role",
                        post("/api/v1/admin/orders/after-sales/1/retry")
                                .header("X-User-Type", "merchant"),
                        200,
                        40010007),
                Arguments.of(
                        "platform review missing case",
                        json(
                                put("/api/v1/admin/orders/after-sales/1/review"),
                                "{\"approved\":true}"),
                        200,
                        40010009),
                Arguments.of(
                        "after-sale application validation",
                        json(u(post("/api/v1/orders/no/ABSENT/after-sale")), "{\"reason\":\"\"}"),
                        400,
                        400),
                Arguments.of(
                        "checkout validation", json(u(post("/api/v1/orders")), "{}"), 400, 400));
    }

    private static JsonNode body(MockHttpServletRequestBuilder request, int http, int code)
            throws Exception {
        var response = mvc.perform(request).andReturn().getResponse();
        assertThat(response.getStatus()).isEqualTo(http);
        var body = JSON.readTree(response.getContentAsString());
        assertThat(body.get("code").isIntegralNumber()).isTrue();
        assertThat(body.get("code").intValue()).isEqualTo(code);
        assertThat(body.get("message").isString()).isTrue();
        if (code != 200) {
            assertThat(body.has("data")).isFalse();
            assertThat(body.get("message").asText()).isNotBlank();
        }
        return body;
    }

    private static void insertClaim(
            long orderId, String shippingNo, boolean managed, LocalDateTime expiresAt) {
        jdbc.update(
                "INSERT INTO order_shipping_claim(order_id, shipping_no, shipping_id, managed,"
                    + " expires_at) VALUES (?, ?, 801, ?, ?)",
                orderId,
                shippingNo,
                managed,
                expiresAt);
    }

    private static LocalDateTime expiry(long orderId, String shippingNo) {
        return independentJdbc.queryForObject(
                "SELECT expires_at FROM order_shipping_claim WHERE order_id=? AND shipping_no=?",
                LocalDateTime.class,
                orderId,
                shippingNo);
    }

    private static int claimRows() {
        return independentJdbc.queryForObject(
                "SELECT COUNT(*) FROM order_shipping_claim", Integer.class);
    }

    private static JsonNode event(String topic) {
        var payloads =
                independentJdbc.queryForList(
                        "SELECT payload_json FROM message_outbox WHERE topic=?",
                        String.class,
                        topic);
        assertThat(payloads).hasSize(1);
        return JSON.readTree(payloads.getFirst());
    }
}

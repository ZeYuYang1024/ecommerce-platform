package com.ecommerce.order.aftersale;

import static com.ecommerce.common.constant.OrderStatus.PAID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;

import com.ecommerce.order.baseline.OrderMySqlFixture;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import tools.jackson.databind.json.JsonMapper;

import java.time.LocalDateTime;

@Execution(ExecutionMode.SAME_THREAD)
@ResourceLock("order-phase1-sandbox")
@EnabledIfEnvironmentVariable(named = "ORDER_PHASE1_MYSQL_PORT", matches = ".+")
class OrderAfterSalesTest extends OrderMySqlFixture {
    private static final LocalDateTime CREATED = LocalDateTime.of(2025, 3, 1, 12, 0);
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Test
    void buyerRoleAndOwnershipKeepErrorCodesAndExplicitNullQualification() throws Exception {
        seed(LONG_ID, "BUYER-SALE", PAID, CREATED);
        String path = "/api/v1/orders/no/BUYER-SALE/after-sale";

        mvc.perform(get(path).header("X-User-Type", "merchant").header("X-User-Id", BUYER))
                .andExpect(jsonPath("$.code").value(40010007));
        mvc.perform(get(path).header("X-User-Type", "user").header("X-User-Id", BUYER + 1))
                .andExpect(jsonPath("$.code").value(40010001));
        var authorized =
                mvc.perform(get(path).header("X-User-Type", "user").header("X-User-Id", BUYER))
                        .andExpect(jsonPath("$.data.canApply").value(true))
                        .andReturn()
                        .getResponse();
        var data = JSON.readTree(authorized.getContentAsString()).get("data");
        assertThat(data.has("application")).isTrue();
        assertThat(data.get("application").isNull()).isTrue();
        assertThat(data.get("refundableAmount").decimalValue()).isEqualByComparingTo("20.00");
    }

    @Test
    void merchantReviewCannotReachPlatformMixedCaseAndPageKeepsOriginalTypes() throws Exception {
        seed(LONG_ID, "OWN-SALE", PAID, CREATED);
        seed(LONG_ID + 1, "MIX-SALE", PAID, CREATED);
        item(LONG_ID + 1, "MIX-SALE", 107, 207, 98L, true, LONG_ID + 400);
        var own = apply("OWN-SALE");
        var mixed = apply("MIX-SALE");
        assertThat(own.get("merchantId").asText()).isEqualTo(Long.toString(MERCHANT));
        assertThat(mixed.get("merchantId").isNull()).isTrue();
        assertThat(mixed.get("refundAttempt").isIntegralNumber()).isTrue();
        assertThat(mixed.get("status").asText()).isEqualTo("PENDING");
        assertThat(mixed.get("createdAt").asText())
                .matches("\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}");

        var page =
                mvc.perform(
                                get("/api/v1/admin/merchant/orders/after-sales")
                                        .header("X-Merchant-Id", MERCHANT))
                        .andExpect(jsonPath("$.data.total").value("1"))
                        .andReturn()
                        .getResponse();
        assertThat(
                        JSON.readTree(page.getContentAsString())
                                .get("data")
                                .get("records")
                                .get(0)
                                .get("id"))
                .isEqualTo(own.get("id"));
        mvc.perform(get("/api/v1/admin/orders/after-sales"))
                .andExpect(jsonPath("$.data.total").value("2"));
        mvc.perform(
                        decision(
                                        "/api/v1/admin/merchant/orders/after-sales/{id}/review",
                                        mixed.get("id").asText())
                                .header("X-Merchant-Id", MERCHANT))
                .andExpect(jsonPath("$.code").value(40010009));
        mvc.perform(
                        decision(
                                        "/api/v1/admin/merchant/orders/after-sales/{id}/review",
                                        own.get("id").asText())
                                .header("X-Merchant-Id", MERCHANT))
                .andExpect(jsonPath("$.data.status").value("REFUNDING"));
        mvc.perform(
                        decision(
                                "/api/v1/admin/orders/after-sales/{id}/review",
                                mixed.get("id").asText()))
                .andExpect(jsonPath("$.data.status").value("REFUNDING"));
    }

    private tools.jackson.databind.JsonNode apply(String orderNo) throws Exception {
        var response =
                mvc.perform(
                                post("/api/v1/orders/no/{orderNo}/after-sale", orderNo)
                                        .header("X-User-Type", "user")
                                        .header("X-User-Id", BUYER)
                                        .contentType("application/json")
                                        .content("{\"reason\":\"fixture\"}"))
                        .andExpect(jsonPath("$.code").value(200))
                        .andReturn()
                        .getResponse();
        return JSON.readTree(response.getContentAsString()).get("data");
    }

    private static MockHttpServletRequestBuilder decision(String path, String id) {
        return put(path, id).contentType("application/json").content("{\"approved\":true}");
    }
}

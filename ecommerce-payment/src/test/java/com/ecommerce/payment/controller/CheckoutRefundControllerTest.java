package com.ecommerce.payment.controller;

import com.ecommerce.common.checkout.CheckoutV2.Association;
import com.ecommerce.common.checkout.CheckoutV2.RefundEvidence;
import com.ecommerce.common.checkout.CheckoutV2.RefundPage;
import com.ecommerce.common.checkout.CheckoutV2.RefundType;
import com.ecommerce.payment.service.RefundLedger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.RequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.only;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class CheckoutRefundControllerTest {
    private static final String PATH = "/internal/checkout/v2/refunds";
    private static final String TOKEN = "X-Checkout-Token";
    private static final String ORDER = "o".repeat(32);
    private static final String MEMBER = "m".repeat(32);
    private static final String ORDER_NO = "1234567890abcdef".repeat(2);

    private final RefundLedger ledger = mock(RefundLedger.class);

    private MockMvc mvc(String orderToken, String memberToken) {
        return MockMvcBuilders.standaloneSetup(
                new CheckoutRefundController(ledger, orderToken, memberToken)).build();
    }

    @Test
    void orderUsesDefaultsAndReceivesRefundEvidence() throws Exception {
        var association = new Association("request-1", 7L, null, 1, "V2");
        var item = new RefundEvidence("pay-1", "refund-1", ORDER_NO, 42L,
                BigDecimal.TEN, BigDecimal.ONE, BigDecimal.ONE, RefundType.PARTIAL,
                "SUCCESS", Instant.EPOCH, List.of(association), "{}");
        when(ledger.page(null, 0L, 100)).thenReturn(new RefundPage(List.of(item), "73"));

        mvc(ORDER, MEMBER).perform(get(PATH).header(TOKEN, ORDER))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.message").value("success"))
                .andExpect(jsonPath("$.data.nextCursor").isString())
                .andExpect(jsonPath("$.data.nextCursor").value("73"))
                .andExpect(jsonPath("$.data.items.length()").value(1))
                .andExpect(jsonPath("$.data.items[0].refundNo").value("refund-1"))
                .andExpect(jsonPath("$.data.items[0].orderNo").value(ORDER_NO))
                .andExpect(jsonPath("$.data.items[0].associations[0].requestKey").value("request-1"));
        verify(ledger, only()).page(null, 0L, 100);
    }

    @Test
    void memberCanQueryAtUpperBounds() throws Exception {
        assertPage(mvc(ORDER, MEMBER), get(PATH).header(TOKEN, MEMBER)
                .param("orderNo", ORDER_NO).param("cursor", "9223372036854775807")
                .param("limit", "500"), ORDER_NO, Long.MAX_VALUE, 500);
    }

    @Test
    void emptyPaginationUsesDefaultsWithInvalidMemberConfig() throws Exception {
        assertPage(mvc(ORDER, "short"), get(PATH).header(TOKEN, ORDER)
                .param("cursor", "").param("limit", ""), null, 0L, 100);
    }

    @Test
    void memberCanUseMinimumLimitWithInvalidOrderConfig() throws Exception {
        assertPage(mvc("short", MEMBER), get(PATH).header(TOKEN, MEMBER)
                .param("cursor", "01").param("limit", "1"), null, 1L, 1);
    }

    private void assertPage(MockMvc mvc, RequestBuilder request, String orderNo, long cursor, int limit)
            throws Exception {
        when(ledger.page(orderNo, cursor, limit)).thenReturn(new RefundPage(List.of(), "87"));
        mvc.perform(request)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.nextCursor").isString())
                .andExpect(jsonPath("$.data.nextCursor").value("87"))
                .andExpect(jsonPath("$.data.items").isArray())
                .andExpect(jsonPath("$.data.items").isEmpty());
        verify(ledger, only()).page(orderNo, cursor, limit);
    }

    @Test
    void rejectsMissingWrongDuplicateAndCombinedTokensBeforeValidation() throws Exception {
        var mvc = mvc(ORDER, MEMBER);
        mvc.perform(get(PATH)).andExpect(status().isForbidden());
        mvc.perform(get(PATH).header(TOKEN, "x".repeat(32))).andExpect(status().isForbidden());
        mvc.perform(get(PATH).header(TOKEN, ORDER, ORDER)).andExpect(status().isForbidden());
        mvc.perform(get(PATH).header(TOKEN, ORDER, MEMBER)).andExpect(status().isForbidden());
        mvc.perform(get(PATH).header(TOKEN, ORDER + "," + MEMBER)).andExpect(status().isForbidden());
        mvc.perform(get(PATH).header(TOKEN, "wrong").param("limit", "bad"))
                .andExpect(status().isForbidden());
        verifyNoInteractions(ledger);
    }

    @Test
    void matchingInvalidConfigurationCannotAuthorize() throws Exception {
        mvc("", "").perform(get(PATH).header(TOKEN, "")).andExpect(status().isForbidden());
        mvc("short", "short").perform(get(PATH).header(TOKEN, "short")).andExpect(status().isForbidden());
        mvc("short", MEMBER).perform(get(PATH).header(TOKEN, "short")).andExpect(status().isForbidden());
        mvc(ORDER, "short").perform(get(PATH).header(TOKEN, "short")).andExpect(status().isForbidden());
        verifyNoInteractions(ledger);
    }

    @ParameterizedTest
    @CsvSource({
            "orderNo, '   '",
            "orderNo, 1234567890abcdef1234567890abcdef1",
            "cursor, -1",
            "cursor, 9223372036854775808",
            "cursor, 10000000000000000000",
            "limit, 0",
            "limit, 01",
            "limit, 501",
            "limit, bad"
    })
    void invalidQueryNeverReadsLedger(String name, String value) throws Exception {
        mvc(ORDER, MEMBER).perform(get(PATH).header(TOKEN, ORDER).param(name, value))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(ledger);
    }
}

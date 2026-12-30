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
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class CheckoutRefundControllerTest {
    private static final String PATH = "/internal/checkout/v2/refunds";
    private static final String TOKEN = "X-Checkout-Token";
    private static final String ORDER_TOKEN = "test-order-" + "o".repeat(32);
    private static final String MEMBER_TOKEN = "test-member-" + "m".repeat(32);

    private final RefundLedger ledger = mock(RefundLedger.class);
    private final MockMvc mvc = controller(ORDER_TOKEN, MEMBER_TOKEN);

    private MockMvc controller(String orderToken, String memberToken) {
        return MockMvcBuilders.standaloneSetup(
                new CheckoutRefundController(ledger, orderToken, memberToken)).build();
    }

    @Test
    void orderTokenReturnsRefundsWithDefaultPagination() throws Exception {
        var evidence = new RefundEvidence("P1", "R1", "O1", 1L, BigDecimal.ONE, BigDecimal.ONE,
                BigDecimal.ONE, RefundType.FULL, "SUCCESS", Instant.EPOCH,
                List.of(new Association("request-1", 1L, null, 1, "ORDER")), "message");
        when(ledger.page(null, 0L, 100)).thenReturn(new RefundPage(List.of(evidence), "42"));

        mvc.perform(get(PATH).header(TOKEN, ORDER_TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.message").value("success"))
                .andExpect(jsonPath("$.data.items").isArray())
                .andExpect(jsonPath("$.data.items[0].refundNo").value("R1"))
                .andExpect(jsonPath("$.data.nextCursor").isString())
                .andExpect(jsonPath("$.data.nextCursor").value("42"));

        verify(ledger).page(null, 0L, 100);
    }

    @Test
    void memberTokenAcceptsMaximumQueryValues() throws Exception {
        String orderNo = "1".repeat(32);
        String cursor = "9223372036854775807";
        when(ledger.page(orderNo, Long.MAX_VALUE, 500)).thenReturn(new RefundPage(List.of(), cursor));

        mvc.perform(get(PATH).header(TOKEN, MEMBER_TOKEN)
                        .param("orderNo", orderNo).param("cursor", cursor).param("limit", "500"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.message").value("success"))
                .andExpect(jsonPath("$.data.items").isArray())
                .andExpect(jsonPath("$.data.items").isEmpty())
                .andExpect(jsonPath("$.data.nextCursor").isString())
                .andExpect(jsonPath("$.data.nextCursor").value(cursor));

        verify(ledger).page(orderNo, Long.MAX_VALUE, 500);
    }

    @Test
    void rejectsMissingWrongOrDuplicateTokens() throws Exception {
        mvc.perform(get(PATH)).andExpect(status().isForbidden());
        mvc.perform(get(PATH).header(TOKEN, "x".repeat(32))).andExpect(status().isForbidden());
        mvc.perform(get(PATH).header(TOKEN, ORDER_TOKEN, MEMBER_TOKEN)).andExpect(status().isForbidden());
        verifyNoInteractions(ledger);
    }

    @Test
    void rejectsRequestsWhenBothTokensAreUnconfigured() throws Exception {
        MockMvc unconfigured = controller("", "");
        unconfigured.perform(get(PATH).header(TOKEN, ORDER_TOKEN)).andExpect(status().isForbidden());
        unconfigured.perform(get(PATH).header(TOKEN, "")).andExpect(status().isForbidden());
        verifyNoInteractions(ledger);
    }

    @Test
    void checksAuthenticationBeforeQueryValidation() throws Exception {
        mvc.perform(get(PATH).param("orderNo", " ").param("cursor", "-1").param("limit", "abc"))
                .andExpect(status().isForbidden());
        verifyNoInteractions(ledger);
    }

    @ParameterizedTest
    @CsvSource({
            "orderNo, '   '",
            "orderNo, 123456789012345678901234567890123",
            "cursor, -1",
            "cursor, 9223372036854775808",
            "limit, 0",
            "limit, abc",
            "limit, 501"
    })
    void rejectsInvalidQueryParameter(String name, String value) throws Exception {
        mvc.perform(get(PATH).header(TOKEN, ORDER_TOKEN).param(name, value))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(ledger);
    }
}

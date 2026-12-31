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
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class CheckoutRefundControllerTest {
    private static final String PATH = "/internal/checkout/v2/refunds";
    private static final String TOKEN = "X-Checkout-Token";
    private static final String ORDER = "o".repeat(32);
    private static final String MEMBER = "m".repeat(32);
    private static final String WRONG = "x".repeat(32);

    private final RefundLedger ledger = mock(RefundLedger.class);
    private final MockMvc mvc = client(ORDER, MEMBER);

    private MockMvc client(String orderToken, String memberToken) {
        return MockMvcBuilders.standaloneSetup(
                new CheckoutRefundController(ledger, orderToken, memberToken)).build();
    }

    @Test
    void orderTokenUsesDefaultPage() throws Exception {
        when(ledger.page(null, 0L, 100)).thenReturn(samplePage());
        assertPage(mvc.perform(get(PATH).header(TOKEN, ORDER)));
        verify(ledger).page(null, 0L, 100);
    }

    @Test
    void memberTokenAcceptsOrderFilterAndMaximumPageBounds() throws Exception {
        when(ledger.page("O1", Long.MAX_VALUE, 500)).thenReturn(samplePage());
        assertPage(mvc.perform(get(PATH).header(TOKEN, MEMBER)
                .param("orderNo", "O1").param("cursor", "9223372036854775807").param("limit", "500")));
        verify(ledger).page("O1", Long.MAX_VALUE, 500);
    }

    private static RefundPage samplePage() {
        var link = new Association("K1", 42L, null, 1, "AFTER_SALE");
        var refund = new RefundEvidence("P1", "R1", "O1", 7L, BigDecimal.TEN,
                BigDecimal.ONE, BigDecimal.ONE, RefundType.PARTIAL, "SUCCESS",
                Instant.parse("2026-01-01T00:00:00Z"), List.of(link), "{}");
        return new RefundPage(List.of(refund), "123");
    }

    private static void assertPage(ResultActions response) throws Exception {
        response.andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.message").value("success"))
                .andExpect(jsonPath("$.data.items.length()").value(1))
                .andExpect(jsonPath("$.data.items[0].paymentNo").value("P1"))
                .andExpect(jsonPath("$.data.items[0].refundNo").value("R1"))
                .andExpect(jsonPath("$.data.items[0].orderNo").value("O1"))
                .andExpect(jsonPath("$.data.items[0].refundAmount").value(1.0))
                .andExpect(jsonPath("$.data.items[0].refundStatus").value("SUCCESS"))
                .andExpect(jsonPath("$.data.items[0].associations[0].requestKey").value("K1"))
                .andExpect(jsonPath("$.data.nextCursor").isString())
                .andExpect(jsonPath("$.data.nextCursor").value("123"));
    }

    @Test
    void rejectsMissingToken() throws Exception {
        mvc.perform(get(PATH)).andExpect(status().isForbidden());
        verifyNoInteractions(ledger);
    }

    @Test
    void rejectsWrongToken() throws Exception {
        mvc.perform(get(PATH).header(TOKEN, WRONG)).andExpect(status().isForbidden());
        verifyNoInteractions(ledger);
    }

    @Test
    void rejectsDuplicateValidHeaders() throws Exception {
        mvc.perform(get(PATH).header(TOKEN, ORDER, ORDER)).andExpect(status().isForbidden());
        verifyNoInteractions(ledger);
    }

    @Test
    void rejectsRequestsWhenBothTokensAreUnconfigured() throws Exception {
        client("", "").perform(get(PATH).header(TOKEN, ORDER)).andExpect(status().isForbidden());
        verifyNoInteractions(ledger);
    }

    @Test
    void authenticatesBeforeValidatingParameters() throws Exception {
        mvc.perform(get(PATH).header(TOKEN, WRONG)
                .param("orderNo", " ").param("cursor", "abc").param("limit", "501"))
                .andExpect(status().isForbidden());
        verifyNoInteractions(ledger);
    }

    @ParameterizedTest
    @CsvSource({
            "orderNo, '   '",
            "orderNo, 123456789012345678901234567890123",
            "cursor, abc",
            "cursor, 9223372036854775808",
            "limit, 0",
            "limit, 501"
    })
    void rejectsInvalidParametersAfterAuthentication(String name, String value) throws Exception {
        mvc.perform(get(PATH).header(TOKEN, ORDER).param(name, value))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(ledger);
    }
}

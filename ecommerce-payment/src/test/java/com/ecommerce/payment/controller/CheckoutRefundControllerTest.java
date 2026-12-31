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
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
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
    private static final String ORDER_TOKEN = "o".repeat(32);
    private static final String MEMBER_TOKEN = "m".repeat(32);
    private static final String ORDER_NO = "12345678901234567890123456789012";

    private final RefundLedger ledger = mock(RefundLedger.class);
    private final MockMvc mvc = controller(ORDER_TOKEN, MEMBER_TOKEN);

    private MockMvc controller(String orderToken, String memberToken) {
        return MockMvcBuilders.standaloneSetup(
                new CheckoutRefundController(ledger, orderToken, memberToken)).build();
    }

    @Test
    void orderTokenUsesDefaultPage() throws Exception {
        var association = new Association("request-1", 1L, null, 1, "AFTER_SALE");
        var evidence = new RefundEvidence("payment-1", "refund-1", ORDER_NO, 1L,
                BigDecimal.TEN, BigDecimal.ONE, BigDecimal.ONE, RefundType.PARTIAL,
                "SUCCESS", Instant.EPOCH, List.of(association), "message");
        when(ledger.page(null, 0L, 100)).thenReturn(new RefundPage(List.of(evidence), "9007199254740993"));

        mvc.perform(get(PATH).header(TOKEN, ORDER_TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.items.length()").value(1))
                .andExpect(jsonPath("$.data.items[0].refundNo").value("refund-1"))
                .andExpect(jsonPath("$.data.items[0].orderNo").value(ORDER_NO))
                .andExpect(jsonPath("$.data.nextCursor").isString())
                .andExpect(jsonPath("$.data.nextCursor").value("9007199254740993"));
        verify(ledger, only()).page(null, 0L, 100);
    }

    @Test
    void memberTokenAcceptsMaximumQueryValues() throws Exception {
        String cursor = Long.toString(Long.MAX_VALUE);
        when(ledger.page(ORDER_NO, Long.MAX_VALUE, 500)).thenReturn(new RefundPage(List.of(), cursor));

        mvc.perform(get(PATH).header(TOKEN, MEMBER_TOKEN)
                        .param("orderNo", ORDER_NO).param("cursor", cursor).param("limit", "500"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.items").isArray())
                .andExpect(jsonPath("$.data.items").isEmpty())
                .andExpect(jsonPath("$.data.nextCursor").isString())
                .andExpect(jsonPath("$.data.nextCursor").value(cursor));
        verify(ledger, only()).page(ORDER_NO, Long.MAX_VALUE, 500);
    }

    @Test
    void rejectsMissingToken() throws Exception {
        assertForbidden(mvc, get(PATH));
    }

    @Test
    void rejectsWrongToken() throws Exception {
        assertForbidden(mvc, get(PATH).header(TOKEN, "x".repeat(32)));
    }

    @Test
    void rejectsMultipleValidTokens() throws Exception {
        assertForbidden(mvc, get(PATH).header(TOKEN, ORDER_TOKEN, MEMBER_TOKEN));
    }

    @Test
    void rejectsTokenWhenNeitherCredentialIsConfigured() throws Exception {
        assertForbidden(controller("", ""), get(PATH).header(TOKEN, ORDER_TOKEN));
    }

    @Test
    void checksAuthenticationBeforeInvalidQuery() throws Exception {
        assertForbidden(mvc, get(PATH).param("cursor", "invalid").param("limit", "0"));
    }

    private void assertForbidden(MockMvc client, MockHttpServletRequestBuilder request) throws Exception {
        client.perform(request).andExpect(status().isForbidden());
        verifyNoInteractions(ledger);
    }

    @ParameterizedTest
    @CsvSource({
            "orderNo, '   '",
            "orderNo, 123456789012345678901234567890123",
            "cursor, -1",
            "cursor, 9223372036854775808",
            "limit, 0",
            "limit, 501"
    })
    void rejectsInvalidQueryBeforeReadingLedger(String parameter, String value) throws Exception {
        mvc.perform(get(PATH).header(TOKEN, ORDER_TOKEN).param(parameter, value))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(ledger);
    }
}

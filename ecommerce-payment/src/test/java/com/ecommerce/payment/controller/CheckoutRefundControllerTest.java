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

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class CheckoutRefundControllerTest {
    private static final String PATH = "/internal/checkout/v2/refunds";
    private static final String TOKEN = "X-Checkout-Token";
    private static final String ORDER_TOKEN = "Order123".repeat(4);
    private static final String MEMBER_TOKEN = "Member12".repeat(4);
    private static final String ORDER_NO = "12345678901234567890123456789012";

    private final RefundLedger ledger = mock(RefundLedger.class);
    private final MockMvc mvc = controller(ORDER_TOKEN, MEMBER_TOKEN);

    private MockMvc controller(String orderToken, String memberToken) {
        return MockMvcBuilders.standaloneSetup(
                new CheckoutRefundController(ledger, orderToken, memberToken)).build();
    }

    @Test
    void orderTokenUsesDefaultPage() throws Exception {
        when(ledger.page(null, 0L, 100)).thenReturn(page("R1", "42"));

        mvc.perform(get(PATH).header(TOKEN, ORDER_TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items.length()").value(1))
                .andExpect(jsonPath("$.data.items[0].refundNo").value("R1"))
                .andExpect(jsonPath("$.data.nextCursor").isString())
                .andExpect(jsonPath("$.data.nextCursor").value("42"));
        verify(ledger).page(null, 0L, 100);
        verifyNoMoreInteractions(ledger);
    }

    @Test
    void memberTokenAcceptsUpperBounds() throws Exception {
        when(ledger.page(ORDER_NO, Long.MAX_VALUE, 500)).thenReturn(page("R2", "73"));

        mvc.perform(get(PATH).header(TOKEN, MEMBER_TOKEN).param("orderNo", ORDER_NO)
                        .param("cursor", "9223372036854775807").param("limit", "500"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items.length()").value(1))
                .andExpect(jsonPath("$.data.items[0].refundNo").value("R2"))
                .andExpect(jsonPath("$.data.nextCursor").isString())
                .andExpect(jsonPath("$.data.nextCursor").value("73"));
        verify(ledger).page(ORDER_NO, Long.MAX_VALUE, 500);
        verifyNoMoreInteractions(ledger);
    }

    private static RefundPage page(String refundNo, String nextCursor) {
        var link = new Association("request", 1L, null, 1, "V2");
        var evidence = new RefundEvidence("P1", refundNo, ORDER_NO, 1L,
                BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE, RefundType.FULL,
                "SUCCESS", Instant.EPOCH, List.of(link), "{}");
        return new RefundPage(List.of(evidence), nextCursor);
    }

    @Test
    void missingToken() throws Exception {
        assertForbidden(mvc, get(PATH));
    }

    @Test
    void wrongToken() throws Exception {
        assertForbidden(mvc, get(PATH).header(TOKEN, "X".repeat(32)));
    }

    @Test
    void duplicateValidToken() throws Exception {
        assertForbidden(mvc, get(PATH).header(TOKEN, ORDER_TOKEN, ORDER_TOKEN));
    }

    @Test
    void neitherTokenConfigured() throws Exception {
        assertForbidden(controller("", ""), get(PATH).header(TOKEN, ORDER_TOKEN));
    }

    @Test
    void authorizationPrecedesParameterValidation() throws Exception {
        assertForbidden(mvc, get(PATH).param("cursor", "-1"));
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
    void rejectsInvalidParameterBeforeLedgerAccess(String name, String value) throws Exception {
        mvc.perform(get(PATH).header(TOKEN, ORDER_TOKEN).param(name, value))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(ledger);
    }
}

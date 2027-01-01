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
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class CheckoutRefundControllerTest {
    private static final String PATH = "/internal/checkout/v2/refunds";
    private static final String TOKEN = "X-Checkout-Token";
    private static final String ORDER_TOKEN = "Order123".repeat(4);
    private static final String MEMBER_TOKEN = "Member12".repeat(4);
    private static final String WRONG_TOKEN = "Wrong123".repeat(4);
    private static final String ORDER_NO = "ORD12345".repeat(4);

    private final RefundLedger ledger = mock(RefundLedger.class);
    private final MockMvc mvc = controller(ORDER_TOKEN, MEMBER_TOKEN);

    private MockMvc controller(String orderToken, String memberToken) {
        return MockMvcBuilders.standaloneSetup(
                new CheckoutRefundController(ledger, orderToken, memberToken)).build();
    }

    @Test
    void orderTokenUsesDefaultsAndReturnsRefundDetails() throws Exception {
        var link = new Association("request-1", 1L, null, 1, "V2");
        var refund = new RefundEvidence("PAY1", "REF1", ORDER_NO, 7L,
                BigDecimal.TEN, BigDecimal.ONE, BigDecimal.ONE, RefundType.PARTIAL,
                "SUCCESS", Instant.EPOCH, List.of(link), "{}");
        when(ledger.page(null, 0L, 100)).thenReturn(new RefundPage(List.of(refund), "42"));

        mvc.perform(get(PATH).header(TOKEN, ORDER_TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.items.length()").value(1))
                .andExpect(jsonPath("$.data.items[0].refundNo").value("REF1"))
                .andExpect(jsonPath("$.data.items[0].orderNo").value(ORDER_NO))
                .andExpect(jsonPath("$.data.items[0].associations[0].requestKey").value("request-1"))
                .andExpect(jsonPath("$.data.nextCursor").isString())
                .andExpect(jsonPath("$.data.nextCursor").value("42"));

        verify(ledger).page(null, 0L, 100);
        verifyNoMoreInteractions(ledger);
    }

    @Test
    void memberTokenAcceptsUpperBounds() throws Exception {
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

        verify(ledger).page(ORDER_NO, Long.MAX_VALUE, 500);
        verifyNoMoreInteractions(ledger);
    }

    private void assertForbidden(MockMvc target, MockHttpServletRequestBuilder request) throws Exception {
        target.perform(request).andExpect(status().isForbidden());
        verifyNoInteractions(ledger);
    }

    @Test
    void rejectsMissingToken() throws Exception {
        assertForbidden(mvc, get(PATH));
    }

    @Test
    void rejectsWrongToken() throws Exception {
        assertForbidden(mvc, get(PATH).header(TOKEN, WRONG_TOKEN));
    }

    @Test
    void rejectsRepeatedValidHeader() throws Exception {
        assertForbidden(mvc, get(PATH).header(TOKEN, ORDER_TOKEN, ORDER_TOKEN));
    }

    @Test
    void rejectsTokenWhenNeitherTokenIsConfigured() throws Exception {
        assertForbidden(controller("", ""), get(PATH).header(TOKEN, MEMBER_TOKEN));
    }

    @Test
    void rejectsWrongTokenBeforeValidatingLimit() throws Exception {
        assertForbidden(mvc, get(PATH).header(TOKEN, WRONG_TOKEN).param("limit", "bad"));
    }

    @ParameterizedTest
    @CsvSource({
            "orderNo, '   '",
            "orderNo, ORD12345ORD12345ORD12345ORD12345X",
            "cursor, -1",
            "cursor, 9223372036854775808",
            "limit, 0",
            "limit, 501",
            "limit, bad"
    })
    void rejectsInvalidParameterWithValidToken(String name, String value) throws Exception {
        mvc.perform(get(PATH).header(TOKEN, ORDER_TOKEN).param(name, value))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(ledger);
    }
}

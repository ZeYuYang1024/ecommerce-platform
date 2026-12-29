package com.ecommerce.payment.controller;

import com.ecommerce.common.checkout.CheckoutV2.RefundPage;
import com.ecommerce.payment.service.RefundLedger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.util.List;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup;

class CheckoutRefundControllerTest {
    private static final String PATH = "/internal/checkout/v2/refunds";
    private static final String HEADER = "X-Checkout-Token";
    private static final String ORDER = "o".repeat(32);
    private static final String MEMBER = "m".repeat(32);
    private static final String WRONG = "w".repeat(32);

    private final RefundLedger ledger = mock(RefundLedger.class);

    private MockMvc mvc(String orderToken, String memberToken) {
        return standaloneSetup(new CheckoutRefundController(ledger, orderToken, memberToken)).build();
    }

    @Test
    void orderScansAllRefundsWithDefaults() throws Exception {
        when(ledger.page(null, 0L, 100)).thenReturn(new RefundPage(List.of(), "123"));

        assertPage(mvc(ORDER, MEMBER).perform(get(PATH).header(HEADER, ORDER)), "123");
        verify(ledger).page(null, 0L, 100);
        verifyNoMoreInteractions(ledger);
    }

    @Test
    void memberQueriesOrderAtMaximumLengthAndPageSize() throws Exception {
        String orderNo = "1".repeat(32);
        when(ledger.page(orderNo, 42L, 500)).thenReturn(new RefundPage(List.of(), "678"));

        assertPage(mvc(ORDER, MEMBER).perform(get(PATH).header(HEADER, MEMBER)
                .param("orderNo", orderNo).param("cursor", "42").param("limit", "500")), "678");
        verify(ledger).page(orderNo, 42L, 500);
        verifyNoMoreInteractions(ledger);
    }

    private void assertPage(ResultActions response, String nextCursor) throws Exception {
        response.andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.message").value("success"))
                .andExpect(jsonPath("$.data.items").isArray())
                .andExpect(jsonPath("$.data.items").isEmpty())
                .andExpect(jsonPath("$.data.nextCursor").isString())
                .andExpect(jsonPath("$.data.nextCursor").value(nextCursor));
    }

    @Test
    void missingToken() throws Exception {
        assertForbidden(get(PATH));
    }

    @Test
    void wrongToken() throws Exception {
        assertForbidden(get(PATH).header(HEADER, WRONG));
    }

    @Test
    void duplicateValidHeaders() throws Exception {
        assertForbidden(get(PATH).header(HEADER, ORDER, ORDER));
    }

    @Test
    void bothTokensUnconfigured() throws Exception {
        mvc("", "").perform(get(PATH).header(HEADER, ORDER)).andExpect(status().isForbidden());
        verifyNoInteractions(ledger);
    }

    @Test
    void authorizationPrecedesNumberValidation() throws Exception {
        assertForbidden(get(PATH).header(HEADER, WRONG).param("cursor", "invalid"));
    }

    private void assertForbidden(MockHttpServletRequestBuilder request) throws Exception {
        mvc(ORDER, MEMBER).perform(request).andExpect(status().isForbidden());
        verifyNoInteractions(ledger);
    }

    @ParameterizedTest
    @CsvSource({
            "orderNo,'   '",
            "orderNo,123456789012345678901234567890123",
            "cursor,-1",
            "cursor,9223372036854775808",
            "limit,0",
            "limit,501"
    })
    void invalidParameterWithValidToken(String name, String value) throws Exception {
        mvc(ORDER, MEMBER).perform(get(PATH).header(HEADER, MEMBER).param(name, value))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(ledger);
    }
}

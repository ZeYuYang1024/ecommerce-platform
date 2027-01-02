package com.ecommerce.payment.controller;

import com.ecommerce.common.checkout.CheckoutV2.RefundPage;
import com.ecommerce.payment.service.RefundLedger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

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
    private static final String HEADER = "X-Checkout-Token";
    private static final String ORDER = "o".repeat(32);
    private static final String MEMBER = "m".repeat(32);

    private final RefundLedger ledger = mock(RefundLedger.class);
    private final MockMvc mvc = mockMvc(ORDER, MEMBER);

    private MockMvc mockMvc(String orderToken, String memberToken) {
        return MockMvcBuilders.standaloneSetup(
                new CheckoutRefundController(ledger, orderToken, memberToken)).build();
    }

    @Test
    void orderUsesDefaultsAndReceivesNextCursor() throws Exception {
        when(ledger.page(null, 0L, 100)).thenReturn(new RefundPage(List.of(), "123"));

        mvc.perform(get(PATH).header(HEADER, ORDER))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.nextCursor").isString())
                .andExpect(jsonPath("$.data.nextCursor").value("123"));

        verify(ledger).page(null, 0L, 100);
        verifyNoMoreInteractions(ledger);
    }

    @Test
    void memberCanRequestUpperBounds() throws Exception {
        String orderNo = "1".repeat(32);
        when(ledger.page(orderNo, Long.MAX_VALUE, 500)).thenReturn(new RefundPage(List.of(), null));

        mvc.perform(get(PATH).header(HEADER, MEMBER).param("orderNo", orderNo)
                        .param("cursor", Long.toString(Long.MAX_VALUE)).param("limit", "500"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.items").isEmpty())
                .andExpect(jsonPath("$.data.nextCursor").doesNotExist());

        verify(ledger).page(orderNo, Long.MAX_VALUE, 500);
        verifyNoMoreInteractions(ledger);
    }

    @Test
    void rejectsMissingToken() throws Exception {
        mvc.perform(get(PATH)).andExpect(status().isForbidden());
        verifyNoInteractions(ledger);
    }

    @Test
    void checksAuthorizationBeforeParameters() throws Exception {
        mvc.perform(get(PATH).param("limit", "0")).andExpect(status().isForbidden());
        verifyNoInteractions(ledger);
    }

    @Test
    void rejectsWrongToken() throws Exception {
        mvc.perform(get(PATH).header(HEADER, "x".repeat(32))).andExpect(status().isForbidden());
        verifyNoInteractions(ledger);
    }

    @Test
    void rejectsDuplicateValidHeaders() throws Exception {
        mvc.perform(get(PATH).header(HEADER, ORDER, ORDER)).andExpect(status().isForbidden());
        verifyNoInteractions(ledger);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "oooooooooooooooooooooooooooooooo"})
    void rejectsTokensWhenUnconfigured(String token) throws Exception {
        mockMvc("", "").perform(get(PATH).header(HEADER, token)).andExpect(status().isForbidden());
        verifyNoInteractions(ledger);
    }

    @ParameterizedTest
    @CsvSource({
            "orderNo, '   '",
            "orderNo, 123456789012345678901234567890123",
            "cursor, -1",
            "cursor, 9223372036854775808",
            "cursor, 00000000000000000000",
            "limit, 0",
            "limit, 501",
            "limit, abc",
            "limit, 01"
    })
    void rejectsInvalidParameters(String name, String value) throws Exception {
        mvc.perform(get(PATH).header(HEADER, MEMBER).param(name, value))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(ledger);
    }
}

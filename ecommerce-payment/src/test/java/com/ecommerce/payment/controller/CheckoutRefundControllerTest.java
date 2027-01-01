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
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class CheckoutRefundControllerTest {
    private static final String PATH = "/internal/checkout/v2/refunds";
    private static final String TOKEN = "X-Checkout-Token";
    private static final String ORDER = "o".repeat(32);
    private static final String MEMBER = "m".repeat(32);

    private final RefundLedger ledger = mock(RefundLedger.class);

    private MockMvc mvc(String orderToken, String memberToken) {
        return MockMvcBuilders.standaloneSetup(
                new CheckoutRefundController(ledger, orderToken, memberToken)).build();
    }

    @Test
    void orderCallerGetsDefaultPage() throws Exception {
        assertDefaultPage(mvc(ORDER, MEMBER), ORDER);
    }

    private void assertDefaultPage(MockMvc mvc, String token) throws Exception {
        when(ledger.page(null, 0L, 100)).thenReturn(new RefundPage(List.of(), "123"));

        mvc.perform(get(PATH).header(TOKEN, token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.nextCursor").isString())
                .andExpect(jsonPath("$.data.nextCursor").value("123"));
        verify(ledger).page(null, 0L, 100);
    }

    @Test
    void memberCallerCanUseUpperBounds() throws Exception {
        String orderNo = "A".repeat(32);
        when(ledger.page(orderNo, Long.MAX_VALUE, 500)).thenReturn(new RefundPage(List.of(), "456"));

        mvc(ORDER, MEMBER).perform(get(PATH).header(TOKEN, MEMBER)
                        .param("orderNo", orderNo)
                        .param("cursor", Long.toString(Long.MAX_VALUE))
                        .param("limit", "500"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.nextCursor").isString())
                .andExpect(jsonPath("$.data.nextCursor").value("456"));
        verify(ledger).page(orderNo, Long.MAX_VALUE, 500);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void invalidConfigurationOnlyDisablesItsOwnCaller(boolean invalidOrder) throws Exception {
        String invalid = "too-short";
        MockMvc mvc = invalidOrder ? mvc(invalid, MEMBER) : mvc(ORDER, invalid);

        mvc.perform(get(PATH).header(TOKEN, invalid)).andExpect(status().isForbidden());
        verifyNoInteractions(ledger);
        assertDefaultPage(mvc, invalidOrder ? MEMBER : ORDER);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void rejectsMissingWrongOrMultipleTokensBeforeValidation(boolean invalidLimit) throws Exception {
        MockMvc mvc = mvc(ORDER, MEMBER);
        String path = invalidLimit ? PATH + "?limit=bad" : PATH;
        String wrong = "x".repeat(32);

        mvc.perform(get(path)).andExpect(status().isForbidden());
        mvc.perform(get(path).header(TOKEN, wrong)).andExpect(status().isForbidden());
        mvc.perform(get(path).header(TOKEN, ORDER, ORDER)).andExpect(status().isForbidden());
        mvc.perform(get(path).header(TOKEN, ORDER, MEMBER)).andExpect(status().isForbidden());
        mvc.perform(get(path).header(TOKEN, wrong, MEMBER)).andExpect(status().isForbidden());
        verifyNoInteractions(ledger);
    }

    @ParameterizedTest
    @CsvSource({
            "orderNo, '   '",
            "orderNo, 123456789012345678901234567890123",
            "cursor, -1",
            "cursor, 9223372036854775808",
            "limit, 0",
            "limit, 501",
            "limit, bad"
    })
    void rejectsInvalidPageParameters(String name, String value) throws Exception {
        mvc(ORDER, MEMBER).perform(get(PATH).header(TOKEN, ORDER).param(name, value))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(ledger);
    }
}

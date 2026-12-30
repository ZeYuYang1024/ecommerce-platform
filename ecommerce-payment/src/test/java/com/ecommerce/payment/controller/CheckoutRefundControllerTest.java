package com.ecommerce.payment.controller;

import com.ecommerce.common.checkout.CheckoutV2.Association;
import com.ecommerce.common.checkout.CheckoutV2.RefundEvidence;
import com.ecommerce.common.checkout.CheckoutV2.RefundPage;
import com.ecommerce.common.checkout.CheckoutV2.RefundType;
import com.ecommerce.payment.service.RefundLedger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup;

class CheckoutRefundControllerTest {
    private static final String PATH = "/internal/checkout/v2/refunds";
    private static final String TOKEN = "X-Checkout-Token";
    private static final String ORDER = "o".repeat(32);
    private static final String MEMBER = "m".repeat(32);
    private static final String WRONG = "x".repeat(32);

    private final RefundLedger ledger = mock(RefundLedger.class);
    private final MockMvc mvc = standaloneSetup(new CheckoutRefundController(ledger, ORDER, MEMBER)).build();

    @Test
    void orderGetsFirstPageWithDefaults() throws Exception {
        var association = new Association("request-1", 1L, null, 1, "AFTER_SALE");
        var evidence = new RefundEvidence("payment-1", "refund-1", "order-1", 1L,
                BigDecimal.TEN, BigDecimal.TEN, BigDecimal.TEN, RefundType.FULL,
                "SUCCESS", Instant.EPOCH, List.of(association), "{}");
        when(ledger.page(null, 0L, 100)).thenReturn(new RefundPage(List.of(evidence), "42"));

        mvc.perform(get(PATH).header(TOKEN, ORDER))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.items[0].refundNo").value("refund-1"))
                .andExpect(jsonPath("$.data.items[0].orderNo").value("order-1"))
                .andExpect(jsonPath("$.data.items[0].associations[0].requestKey").value("request-1"))
                .andExpect(jsonPath("$.data.nextCursor").isString())
                .andExpect(jsonPath("$.data.nextCursor").value("42"));

        verify(ledger).page(null, 0L, 100);
        verifyNoMoreInteractions(ledger);
    }

    @Test
    void memberCanQueryAtUpperBounds() throws Exception {
        String orderNo = "A".repeat(32);
        when(ledger.page(orderNo, Long.MAX_VALUE, 500)).thenReturn(new RefundPage(List.of(), null));

        mvc.perform(get(PATH).header(TOKEN, MEMBER).param("orderNo", orderNo)
                        .param("cursor", "9223372036854775807").param("limit", "500"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.items").isArray())
                .andExpect(jsonPath("$.data.items").isEmpty());

        verify(ledger).page(orderNo, Long.MAX_VALUE, 500);
        verifyNoMoreInteractions(ledger);
    }

    private void assertForbidden(MockHttpServletRequestBuilder request) throws Exception {
        mvc.perform(request).andExpect(status().isForbidden());
        verifyNoInteractions(ledger);
    }

    @Test
    void rejectsMissingToken() throws Exception {
        assertForbidden(get(PATH));
    }

    @Test
    void rejectsWrongToken() throws Exception {
        assertForbidden(get(PATH).header(TOKEN, WRONG));
    }

    @Test
    void rejectsRepeatedOrderToken() throws Exception {
        assertForbidden(get(PATH).header(TOKEN, ORDER, ORDER));
    }

    @Test
    void rejectsTwoDifferentValidTokens() throws Exception {
        assertForbidden(get(PATH).header(TOKEN, ORDER, MEMBER));
    }

    @Test
    void emptyTokenCannotMatchDisabledCredentials() throws Exception {
        MockMvc disabled = standaloneSetup(new CheckoutRefundController(ledger, "", "")).build();
        disabled.perform(get(PATH).header(TOKEN, "")).andExpect(status().isForbidden());
        verifyNoInteractions(ledger);
    }

    @ParameterizedTest
    @ValueSource(strings = {"cursor", "limit"})
    void authenticatesBeforeValidatingPagination(String parameter) throws Exception {
        assertForbidden(get(PATH).header(TOKEN, WRONG).param(parameter, "abc"));
    }

    private void assertBadParameter(String name, String value) throws Exception {
        mvc.perform(get(PATH).header(TOKEN, ORDER).param(name, value))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(ledger);
    }

    @Test
    void rejectsBlankOrderNumber() throws Exception {
        assertBadParameter("orderNo", "   ");
    }

    @Test
    void rejectsOverlongOrderNumber() throws Exception {
        assertBadParameter("orderNo", "A".repeat(33));
    }

    @ParameterizedTest
    @ValueSource(strings = {"-1", "abc", "9223372036854775808", "00000000000000000000"})
    void rejectsInvalidCursor(String cursor) throws Exception {
        assertBadParameter("cursor", cursor);
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "abc", "501", "01"})
    void rejectsInvalidLimit(String limit) throws Exception {
        assertBadParameter("limit", limit);
    }
}

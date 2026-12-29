package com.ecommerce.payment.controller;

import com.ecommerce.common.checkout.CheckoutV2.Association;
import com.ecommerce.common.checkout.CheckoutV2.RefundEvidence;
import com.ecommerce.common.checkout.CheckoutV2.RefundPage;
import com.ecommerce.common.checkout.CheckoutV2.RefundType;
import com.ecommerce.payment.service.RefundLedger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.web.servlet.MockMvc;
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
    private static final String ORDER = "order012345678901234567890123456";
    private static final String MEMBER = "member01234567890123456789012345";
    private static final String WRONG = "wrong012345678901234567890123456";
    private static final String ORDER_NO = "A".repeat(32);
    private static final RefundPage EMPTY = new RefundPage(List.of(), null);

    private final RefundLedger ledger = mock(RefundLedger.class);
    private final MockMvc mvc = controller(ORDER, MEMBER);

    private MockMvc controller(String orderToken, String memberToken) {
        return MockMvcBuilders.standaloneSetup(new CheckoutRefundController(ledger, orderToken, memberToken))
                .build();
    }

    @ParameterizedTest
    @ValueSource(strings = {ORDER, MEMBER})
    void defaultsToFirstPageAcrossOrders(String token) throws Exception {
        when(ledger.page(null, 0L, 100)).thenReturn(EMPTY);

        mvc.perform(get(PATH).header(TOKEN, token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.items").isArray())
                .andExpect(jsonPath("$.data.items").isEmpty());
        verify(ledger, only()).page(null, 0L, 100);
    }

    @ParameterizedTest
    @ValueSource(strings = {ORDER, MEMBER})
    void acceptsMaximumBoundsAndReturnsLastPage(String token) throws Exception {
        when(ledger.page(ORDER_NO, Long.MAX_VALUE, 500)).thenReturn(EMPTY);

        mvc.perform(get(PATH).header(TOKEN, token).param("orderNo", ORDER_NO)
                        .param("cursor", Long.toString(Long.MAX_VALUE)).param("limit", "500"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.items").isArray())
                .andExpect(jsonPath("$.data.items").isEmpty())
                .andExpect(jsonPath("$.data.nextCursor").doesNotExist());
        verify(ledger, only()).page(ORDER_NO, Long.MAX_VALUE, 500);
    }

    @ParameterizedTest
    @ValueSource(strings = {ORDER, MEMBER})
    void returnsEvidenceAndAdvancingStringCursor(String token) throws Exception {
        var link = new Association("request-1", 7L, null, 1, "V2");
        var evidence = new RefundEvidence("payment-1", "refund-1", ORDER_NO, 42L,
                BigDecimal.TEN, BigDecimal.ONE, BigDecimal.ONE, RefundType.PARTIAL,
                "SUCCESS", Instant.parse("2026-01-01T00:00:00Z"), List.of(link), "{}");
        when(ledger.page(ORDER_NO, 17L, 1)).thenReturn(new RefundPage(List.of(evidence), "23"));

        mvc.perform(get(PATH).header(TOKEN, token).param("orderNo", ORDER_NO)
                        .param("cursor", "17").param("limit", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.items.length()").value(1))
                .andExpect(jsonPath("$.data.items[0].refundNo").value("refund-1"))
                .andExpect(jsonPath("$.data.items[0].orderNo").value(ORDER_NO))
                .andExpect(jsonPath("$.data.items[0].associations[0].requestKey").value("request-1"))
                .andExpect(jsonPath("$.data.nextCursor").isString())
                .andExpect(jsonPath("$.data.nextCursor").value("23"));
        verify(ledger, only()).page(ORDER_NO, 17L, 1);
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

    @ParameterizedTest
    @ValueSource(strings = {ORDER, MEMBER})
    void rejectsRepeatedHeadersEvenWhenBothValuesAreValid(String second) throws Exception {
        mvc.perform(get(PATH).header(TOKEN, ORDER, second)).andExpect(status().isForbidden());
        verifyNoInteractions(ledger);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", ORDER, MEMBER})
    void rejectsRequestsWhenNeitherTokenIsConfigured(String token) throws Exception {
        controller("", "").perform(get(PATH).header(TOKEN, token)).andExpect(status().isForbidden());
        verifyNoInteractions(ledger);
    }

    @Test
    void checksAuthorizationBeforeParsingCursor() throws Exception {
        mvc.perform(get(PATH).header(TOKEN, WRONG).param("cursor", "invalid"))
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
            "limit, 501",
            "limit, 01"
    })
    void rejectsInvalidQueryAfterAuthorization(String name, String value) throws Exception {
        mvc.perform(get(PATH).header(TOKEN, MEMBER).param(name, value))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(ledger);
    }
}

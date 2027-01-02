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

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class CheckoutRefundControllerTest {
    private static final String PATH = "/internal/checkout/v2/refunds";
    private static final String TOKEN = "X-Checkout-Token";
    private static final String ORDER = "o".repeat(32);
    private static final String MEMBER = "m".repeat(32);
    private static final String ORDER_NO = "12345678901234567890123456789012";

    private final RefundLedger ledger = mock(RefundLedger.class);
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(
            new CheckoutRefundController(ledger, ORDER, MEMBER)).build();

    @Test
    void orderReadsFirstPageWithDefaults() throws Exception {
        var association = new Association("request-1", 1L, null, 1, "AFTER_SALE");
        var refund = new RefundEvidence("payment-1", "refund-1", ORDER_NO, 1L,
                BigDecimal.TEN, BigDecimal.ONE, BigDecimal.ONE, RefundType.PARTIAL,
                "SUCCESS", Instant.EPOCH, List.of(association), "{}");
        when(ledger.page(null, 0L, 100)).thenReturn(new RefundPage(List.of(refund), "42"));

        mvc.perform(get(PATH).header(TOKEN, ORDER))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.items[0].refundNo").value("refund-1"))
                .andExpect(jsonPath("$.data.nextCursor").isString())
                .andExpect(jsonPath("$.data.nextCursor").value("42"));
        verify(ledger).page(null, 0L, 100);
        verifyNoMoreInteractions(ledger);
    }

    @Test
    void memberReadsFilteredPageAtUpperBounds() throws Exception {
        String cursor = Long.toString(Long.MAX_VALUE);
        when(ledger.page(ORDER_NO, Long.MAX_VALUE, 500)).thenReturn(new RefundPage(List.of(), cursor));

        mvc.perform(get(PATH).header(TOKEN, MEMBER).param("orderNo", ORDER_NO)
                        .param("cursor", cursor).param("limit", "500"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.items").isArray())
                .andExpect(jsonPath("$.data.items").isEmpty())
                .andExpect(jsonPath("$.data.nextCursor").isString())
                .andExpect(jsonPath("$.data.nextCursor").value(cursor));
        verify(ledger).page(ORDER_NO, Long.MAX_VALUE, 500);
        verifyNoMoreInteractions(ledger);
    }

    @Test
    void missingTokenIsForbidden() throws Exception {
        mvc.perform(get(PATH)).andExpect(status().isForbidden());
        verifyNoInteractions(ledger);
    }

    @Test
    void wrongTokenIsForbidden() throws Exception {
        mvc.perform(get(PATH).header(TOKEN, "x".repeat(32))).andExpect(status().isForbidden());
        verifyNoInteractions(ledger);
    }

    @Test
    void duplicateTokensAreForbidden() throws Exception {
        mvc.perform(get(PATH).header(TOKEN, ORDER, ORDER)).andExpect(status().isForbidden());
        verifyNoInteractions(ledger);
    }

    @Test
    void authorizationPrecedesParameterValidation() throws Exception {
        mvc.perform(get(PATH).param("orderNo", " ").param("cursor", "bad").param("limit", "0"))
                .andExpect(status().isForbidden());
        verifyNoInteractions(ledger);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "   ", ORDER_NO + "3"})
    void rejectsInvalidOrderNumber(String orderNo) throws Exception {
        mvc.perform(get(PATH).header(TOKEN, ORDER).param("orderNo", orderNo))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(ledger);
    }

    @ParameterizedTest
    @CsvSource({"cursor,abc", "cursor,-1", "cursor,9223372036854775808", "limit,0", "limit,501"})
    void rejectsInvalidPagination(String name, String value) throws Exception {
        mvc.perform(get(PATH).header(TOKEN, MEMBER).param(name, value))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(ledger);
    }
}

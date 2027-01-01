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
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup;

class CheckoutRefundControllerTest {
    private static final String PATH = "/internal/checkout/v2/refunds";
    private static final String HEADER = "X-Checkout-Token";
    private static final String ORDER_TOKEN = "O".repeat(32);
    private static final String MEMBER_TOKEN = "M".repeat(32);
    private static final String WRONG_TOKEN = "W".repeat(32);

    private final RefundLedger ledger = mock(RefundLedger.class);
    private final MockMvc mvc = setup(ORDER_TOKEN, MEMBER_TOKEN);

    private MockMvc setup(String orderToken, String memberToken) {
        return standaloneSetup(new CheckoutRefundController(ledger, orderToken, memberToken)).build();
    }

    @Test
    void orderTokenReturnsFirstPageWithDefaults() throws Exception {
        var association = new Association("request-1", 1L, null, 1, "AFTER_SALE");
        var evidence = new RefundEvidence("pay-1", "refund-1", "order-1", 1L,
                BigDecimal.TEN, BigDecimal.TEN, BigDecimal.TEN, RefundType.FULL, "SUCCESS",
                Instant.parse("2026-01-01T00:00:00Z"), List.of(association), "{}");
        when(ledger.page(null, 0L, 100)).thenReturn(new RefundPage(List.of(evidence), "42"));

        mvc.perform(get(PATH).header(HEADER, ORDER_TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.message").value("success"))
                .andExpect(jsonPath("$.data.nextCursor").isString())
                .andExpect(jsonPath("$.data.nextCursor").value("42"))
                .andExpect(jsonPath("$.data.items[0].paymentNo").value("pay-1"))
                .andExpect(jsonPath("$.data.items[0].refundNo").value("refund-1"))
                .andExpect(jsonPath("$.data.items[0].orderNo").value("order-1"))
                .andExpect(jsonPath("$.data.items[0].refundStatus").value("SUCCESS"));

        verify(ledger).page(null, 0L, 100);
        verifyNoMoreInteractions(ledger);
    }

    @Test
    void memberTokenAcceptsUpperBounds() throws Exception {
        String orderNo = "A".repeat(32);
        when(ledger.page(orderNo, Long.MAX_VALUE, 500)).thenReturn(new RefundPage(List.of(), null));

        mvc.perform(get(PATH).header(HEADER, MEMBER_TOKEN).param("orderNo", orderNo)
                        .param("cursor", "9223372036854775807").param("limit", "500"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.message").value("success"))
                .andExpect(jsonPath("$.data.items").isArray())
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
    void rejectsWrongToken() throws Exception {
        mvc.perform(get(PATH).header(HEADER, WRONG_TOKEN)).andExpect(status().isForbidden());
        verifyNoInteractions(ledger);
    }

    @Test
    void rejectsRepeatedIdenticalTokens() throws Exception {
        mvc.perform(get(PATH).header(HEADER, ORDER_TOKEN, ORDER_TOKEN)).andExpect(status().isForbidden());
        verifyNoInteractions(ledger);
    }

    @Test
    void rejectsTwoDistinctValidTokens() throws Exception {
        mvc.perform(get(PATH).header(HEADER, ORDER_TOKEN, MEMBER_TOKEN)).andExpect(status().isForbidden());
        verifyNoInteractions(ledger);
    }

    @Test
    void rejectsTokenWhenBothSecretsAreEmpty() throws Exception {
        setup("", "").perform(get(PATH).header(HEADER, ORDER_TOKEN)).andExpect(status().isForbidden());
        verifyNoInteractions(ledger);
    }

    @Test
    void checksAuthorizationBeforeCursor() throws Exception {
        mvc.perform(get(PATH).header(HEADER, WRONG_TOKEN).param("cursor", "abc"))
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
            "limit, 501",
            "limit, 01"
    })
    void rejectsInvalidParameter(String name, String value) throws Exception {
        mvc.perform(get(PATH).header(HEADER, ORDER_TOKEN).param(name, value))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(ledger);
    }
}

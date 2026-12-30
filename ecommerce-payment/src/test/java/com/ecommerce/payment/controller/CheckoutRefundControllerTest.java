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
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.math.BigDecimal;
import java.time.Instant;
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
    private static final String HEADER = "X-Checkout-Token";
    private static final String ORDER_TOKEN = "o".repeat(32);
    private static final String MEMBER_TOKEN = "m".repeat(32);

    private final RefundLedger ledger = mock(RefundLedger.class);

    private MockMvc mvc(String orderToken) {
        return MockMvcBuilders.standaloneSetup(
                new CheckoutRefundController(ledger, orderToken, MEMBER_TOKEN)).build();
    }

    @Test
    void orderTokenUsesDefaultPaginationWithoutOrderFilter() throws Exception {
        var link = new Association("request-1", 1L, null, 1, "V2");
        var refund = new RefundEvidence("P1", "R1", "O1", 7L, BigDecimal.TEN,
                BigDecimal.ONE, BigDecimal.ONE, RefundType.PARTIAL, "SUCCESS",
                Instant.EPOCH, List.of(link), "refunded");
        when(ledger.page(null, 0L, 100)).thenReturn(new RefundPage(List.of(refund), "42"));

        mvc(ORDER_TOKEN).perform(get(PATH).header(HEADER, ORDER_TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.items.length()").value(1))
                .andExpect(jsonPath("$.data.items[0].refundNo").value("R1"))
                .andExpect(jsonPath("$.data.items[0].orderNo").value("O1"))
                .andExpect(jsonPath("$.data.nextCursor").value("42"));

        verify(ledger).page(null, 0L, 100);
    }

    @Test
    void memberTokenAcceptsInclusiveUpperBounds() throws Exception {
        String orderNo = "1".repeat(32);
        when(ledger.page(orderNo, Long.MAX_VALUE, 500)).thenReturn(new RefundPage(List.of(), null));

        mvc(ORDER_TOKEN).perform(get(PATH).header(HEADER, MEMBER_TOKEN)
                        .param("orderNo", orderNo)
                        .param("cursor", "9223372036854775807")
                        .param("limit", "500"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.items").isArray())
                .andExpect(jsonPath("$.data.items").isEmpty())
                .andExpect(jsonPath("$.data.nextCursor").doesNotExist());

        verify(ledger).page(orderNo, Long.MAX_VALUE, 500);
    }

    @Test
    void rejectsMissingToken() throws Exception {
        mvc(ORDER_TOKEN).perform(get(PATH)).andExpect(status().isForbidden());
        verifyNoInteractions(ledger);
    }

    @Test
    void rejectsWrongToken() throws Exception {
        mvc(ORDER_TOKEN).perform(get(PATH).header(HEADER, "x".repeat(32)))
                .andExpect(status().isForbidden());
        verifyNoInteractions(ledger);
    }

    @Test
    void rejectsWrongTokenBeforeValidatingParameters() throws Exception {
        mvc(ORDER_TOKEN).perform(get(PATH).header(HEADER, "x".repeat(32)).param("limit", "0"))
                .andExpect(status().isForbidden());
        verifyNoInteractions(ledger);
    }

    @Test
    void rejectsDuplicateValidTokens() throws Exception {
        mvc(ORDER_TOKEN).perform(get(PATH).header(HEADER, ORDER_TOKEN, ORDER_TOKEN))
                .andExpect(status().isForbidden());
        verifyNoInteractions(ledger);
    }

    @Test
    void rejectsTokenMatchingInvalidConfiguration() throws Exception {
        mvc("short").perform(get(PATH).header(HEADER, "short"))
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
            "limit, 501"
    })
    void rejectsInvalidQueryWithoutReadingLedger(String parameter, String value) throws Exception {
        mvc(ORDER_TOKEN).perform(get(PATH).header(HEADER, ORDER_TOKEN).param(parameter, value))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(ledger);
    }
}

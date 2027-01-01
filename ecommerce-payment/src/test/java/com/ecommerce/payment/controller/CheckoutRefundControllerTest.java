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
    private static final String TOKEN = "X-Checkout-Token";
    private static final String ORDER_TOKEN = "o".repeat(32);
    private static final String MEMBER_TOKEN = "m".repeat(32);

    private final RefundLedger ledger = mock(RefundLedger.class);
    private final MockMvc mvc = controllerWithOrderToken(ORDER_TOKEN);

    private MockMvc controllerWithOrderToken(String orderToken) {
        return MockMvcBuilders.standaloneSetup(
                new CheckoutRefundController(ledger, orderToken, MEMBER_TOKEN)).build();
    }

    @Test
    void orderClientGetsEvidenceWithDefaultPagination() throws Exception {
        var association = new Association("request-1", 1L, null, 1, "AFTER_SALE");
        var evidence = new RefundEvidence("payment-1", "refund-1", "order-1", 1L,
                BigDecimal.TEN, BigDecimal.TEN, BigDecimal.TEN, RefundType.FULL,
                "SUCCESS", Instant.EPOCH, List.of(association), "{}");
        when(ledger.page(null, 0, 100)).thenReturn(new RefundPage(List.of(evidence), "42"));

        mvc.perform(get(PATH).header(TOKEN, ORDER_TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.items[0].refundNo").value("refund-1"))
                .andExpect(jsonPath("$.data.nextCursor").isString())
                .andExpect(jsonPath("$.data.nextCursor").value("42"));
        verify(ledger).page(null, 0, 100);
    }

    @Test
    void memberClientCanQueryAtUpperBounds() throws Exception {
        String orderNo = "1".repeat(32);
        when(ledger.page(orderNo, Long.MAX_VALUE, 500)).thenReturn(new RefundPage(List.of(), null));

        mvc.perform(get(PATH).header(TOKEN, MEMBER_TOKEN)
                        .param("orderNo", orderNo).param("cursor", Long.toString(Long.MAX_VALUE))
                        .param("limit", "500"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.items").isArray())
                .andExpect(jsonPath("$.data.items").isEmpty());
        verify(ledger).page(orderNo, Long.MAX_VALUE, 500);
    }

    @Test
    void requiresExactlyOneValidToken() throws Exception {
        mvc.perform(get(PATH)).andExpect(status().isForbidden());
        mvc.perform(get(PATH).header(TOKEN, "x".repeat(32))).andExpect(status().isForbidden());
        mvc.perform(get(PATH).header(TOKEN, ORDER_TOKEN, ORDER_TOKEN)).andExpect(status().isForbidden());
        verifyNoInteractions(ledger);
    }

    @Test
    void rejectsMatchingTokenWhenConfigurationIsTooShort() throws Exception {
        String shortToken = "o".repeat(31);
        controllerWithOrderToken(shortToken).perform(get(PATH).header(TOKEN, shortToken))
                .andExpect(status().isForbidden());
        verifyNoInteractions(ledger);
    }

    @Test
    void checksAuthorizationBeforeValidatingParameters() throws Exception {
        mvc.perform(get(PATH).param("limit", "501")).andExpect(status().isForbidden());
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
        mvc.perform(get(PATH).header(TOKEN, ORDER_TOKEN).param(parameter, value))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(ledger);
    }
}

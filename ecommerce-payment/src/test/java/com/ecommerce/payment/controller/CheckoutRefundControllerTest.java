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

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class CheckoutRefundControllerTest {
    private static final String PATH = "/internal/checkout/v2/refunds";
    private static final String TOKEN = "X-Checkout-Token";
    private static final String ORDER = "O".repeat(32);
    private static final String MEMBER = "M".repeat(32);
    private static final String ORDER_NO = "12345678901234567890123456789012";

    private final RefundLedger ledger = mock(RefundLedger.class);
    private final MockMvc mvc = controller(ORDER, MEMBER);

    private MockMvc controller(String orderToken, String memberToken) {
        return MockMvcBuilders.standaloneSetup(
                new CheckoutRefundController(ledger, orderToken, memberToken)).build();
    }

    @Test
    void orderCallerGetsDefaultPage() throws Exception {
        assertPage(get(PATH).header(TOKEN, ORDER), null, 0L, 100);
    }

    @Test
    void emptyPaginationValuesUseDefaults() throws Exception {
        assertPage(get(PATH).header(TOKEN, MEMBER).param("cursor", "").param("limit", ""),
                null, 0L, 100);
    }

    @Test
    void memberCallerCanUseMaximumValues() throws Exception {
        assertPage(get(PATH).header(TOKEN, MEMBER).param("orderNo", ORDER_NO)
                .param("cursor", "9223372036854775807").param("limit", "500"),
                ORDER_NO, Long.MAX_VALUE, 500);
    }

    private void assertPage(MockHttpServletRequestBuilder request, String orderNo,
                            long cursor, int limit) throws Exception {
        var evidence = new RefundEvidence("P1", "R1", ORDER_NO, 42L, BigDecimal.TEN,
                BigDecimal.ONE, BigDecimal.ONE, RefundType.PARTIAL, "SUCCESS", Instant.EPOCH,
                List.of(new Association("request1", 7L, null, 1, "AFTER_SALE")), "message1");
        when(ledger.page(orderNo, cursor, limit)).thenReturn(new RefundPage(List.of(evidence), "73"));

        mvc.perform(request)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.items.length()").value(1))
                .andExpect(jsonPath("$.data.items[0].paymentNo").value("P1"))
                .andExpect(jsonPath("$.data.items[0].refundNo").value("R1"))
                .andExpect(jsonPath("$.data.items[0].orderNo").value(ORDER_NO))
                .andExpect(jsonPath("$.data.items[0].refundAmount").value(1.0))
                .andExpect(jsonPath("$.data.items[0].refundStatus").value("SUCCESS"))
                .andExpect(jsonPath("$.data.items[0].associations[0].requestKey").value("request1"))
                .andExpect(jsonPath("$.data.nextCursor").value("73"));
        verify(ledger).page(orderNo, cursor, limit);
        verifyNoMoreInteractions(ledger);
    }

    @Test
    void requiresExactlyOneValidTokenBeforeValidatingParameters() throws Exception {
        mvc.perform(get(PATH)).andExpect(status().isForbidden());
        mvc.perform(get(PATH).header(TOKEN, "X".repeat(32))).andExpect(status().isForbidden());
        mvc.perform(get(PATH).header(TOKEN, ORDER, ORDER)).andExpect(status().isForbidden());
        mvc.perform(get(PATH).header(TOKEN, ORDER, MEMBER)).andExpect(status().isForbidden());
        mvc.perform(get(PATH).param("orderNo", " ").param("cursor", "bad").param("limit", "0"))
                .andExpect(status().isForbidden());
        verifyNoInteractions(ledger);
    }

    @Test
    void emptyConfigurationDeniesAccess() throws Exception {
        var unconfigured = controller("", "");
        unconfigured.perform(get(PATH).header(TOKEN, "")).andExpect(status().isForbidden());
        unconfigured.perform(get(PATH).header(TOKEN, ORDER)).andExpect(status().isForbidden());
        verifyNoInteractions(ledger);
    }

    @ParameterizedTest
    @CsvSource({
            "orderNo, ''", "orderNo, '   '", "orderNo, 123456789012345678901234567890123",
            "cursor, -1", "cursor, abc", "cursor, 9223372036854775808", "cursor, 00000000000000000000",
            "limit, 0", "limit, 501", "limit, 01", "limit, abc"
    })
    void rejectsInvalidParameters(String name, String value) throws Exception {
        mvc.perform(get(PATH).header(TOKEN, ORDER).param(name, value))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(ledger);
    }
}

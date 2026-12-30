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
    private static final String HEADER = "X-Checkout-Token";
    private static final String ORDER = "o".repeat(32);
    private static final String MEMBER = "m".repeat(32);
    private static final String ORDER_NO = "1".repeat(32);

    private final RefundLedger ledger = mock(RefundLedger.class);
    private final MockMvc mvc = controller(ORDER, MEMBER);

    private MockMvc controller(String orderToken, String memberToken) {
        return MockMvcBuilders.standaloneSetup(
                new CheckoutRefundController(ledger, orderToken, memberToken)).build();
    }

    @Test
    void orderTokenUsesDefaults() throws Exception {
        assertPage(get(PATH).header(HEADER, ORDER), null, 0, 100);
    }

    @Test
    void memberTokenAcceptsUpperBounds() throws Exception {
        assertPage(get(PATH).header(HEADER, MEMBER).param("orderNo", ORDER_NO)
                .param("cursor", "9223372036854775807").param("limit", "500"),
                ORDER_NO, Long.MAX_VALUE, 500);
    }

    private void assertPage(MockHttpServletRequestBuilder request, String orderNo, long cursor, int limit)
            throws Exception {
        var association = new Association("request-1", 7L, null, 1, "AFTER_SALE");
        var item = new RefundEvidence("payment-1", "refund-1", ORDER_NO, 42L,
                BigDecimal.TEN, BigDecimal.ONE, BigDecimal.ONE, RefundType.PARTIAL,
                "SUCCESS", Instant.EPOCH, List.of(association), "{}");
        when(ledger.page(orderNo, cursor, limit)).thenReturn(new RefundPage(List.of(item), "123"));

        mvc.perform(request)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.items.length()").value(1))
                .andExpect(jsonPath("$.data.items[0].refundNo").value("refund-1"))
                .andExpect(jsonPath("$.data.items[0].orderNo").value(ORDER_NO))
                .andExpect(jsonPath("$.data.items[0].associations[0].requestKey").value("request-1"))
                .andExpect(jsonPath("$.data.nextCursor").isString())
                .andExpect(jsonPath("$.data.nextCursor").value("123"));
        verify(ledger, only()).page(orderNo, cursor, limit);
    }

    @Test
    void requiresOneValidToken() throws Exception {
        assertForbidden(mvc, get(PATH));
        assertForbidden(mvc, get(PATH).header(HEADER, "x".repeat(32)));
        assertForbidden(mvc, get(PATH).header(HEADER, ORDER, ORDER));
        assertForbidden(mvc, get(PATH).header(HEADER, ORDER + "," + MEMBER));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "1234567890123456789012345678901"})
    void rejectsMatchingInvalidConfiguration(String token) throws Exception {
        assertForbidden(controller(token, MEMBER), get(PATH).header(HEADER, token));
        assertForbidden(controller(ORDER, token), get(PATH).header(HEADER, token));
    }

    @Test
    void checksAuthorizationBeforeParameters() throws Exception {
        assertForbidden(mvc, get(PATH).param("orderNo", " ").param("cursor", "-1").param("limit", "0"));
    }

    private void assertForbidden(MockMvc target, MockHttpServletRequestBuilder request) throws Exception {
        target.perform(request).andExpect(status().isForbidden()).andExpect(content().string(""));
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
            "limit, 01",
            "limit, 501"
    })
    void rejectsInvalidParameter(String name, String value) throws Exception {
        mvc.perform(get(PATH).header(HEADER, ORDER).param(name, value))
                .andExpect(status().isBadRequest())
                .andExpect(content().string(""));
        verifyNoInteractions(ledger);
    }
}

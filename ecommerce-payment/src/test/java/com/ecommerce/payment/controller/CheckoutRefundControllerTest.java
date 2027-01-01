package com.ecommerce.payment.controller;

import com.ecommerce.common.checkout.CheckoutV2.Association;
import com.ecommerce.common.checkout.CheckoutV2.RefundEvidence;
import com.ecommerce.common.checkout.CheckoutV2.RefundPage;
import com.ecommerce.common.checkout.CheckoutV2.RefundType;
import com.ecommerce.payment.service.RefundLedger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.stream.Stream;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.only;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class CheckoutRefundControllerTest {
    private static final String PATH = "/internal/checkout/v2/refunds";
    private static final String TOKEN = "X-Checkout-Token";
    private static final String ORDER = "order-aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
    private static final String MEMBER = "member-" + "b".repeat(32);
    private static final String ORDER_NO = "12345678901234567890123456789012";

    private final RefundLedger ledger = mock(RefundLedger.class);
    private final MockMvc mvc = controller(ORDER, MEMBER);

    private MockMvc controller(String orderToken, String memberToken) {
        return MockMvcBuilders.standaloneSetup(
                new CheckoutRefundController(ledger, orderToken, memberToken)).build();
    }

    private ResultActions successfulPage(MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request)
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.message").value("success"))
                .andExpect(jsonPath("$.data.items").isArray());
    }

    @Test
    void orderTokenReadsDefaultPage() throws Exception {
        var amount = new BigDecimal("10.00");
        var association = new Association("request-1", 1L, null, 1, "V2");
        var refund = new RefundEvidence("payment-1", "refund-1", "order-1", 1L,
                amount, amount, amount, RefundType.FULL, "SUCCESS",
                Instant.parse("2026-01-01T00:00:00Z"), List.of(association), "{}");
        when(ledger.page(null, 0L, 100)).thenReturn(new RefundPage(List.of(refund), "42"));

        successfulPage(get(PATH).header(TOKEN, ORDER))
                .andExpect(jsonPath("$.data.items.length()").value(1))
                .andExpect(jsonPath("$.data.items[0].refundNo").value("refund-1"))
                .andExpect(jsonPath("$.data.items[0].orderNo").value("order-1"))
                .andExpect(jsonPath("$.data.items[0].refundAmount").value(10.0))
                .andExpect(jsonPath("$.data.items[0].refundStatus").value("SUCCESS"))
                .andExpect(jsonPath("$.data.items[0].associations[0].requestKey").value("request-1"))
                .andExpect(jsonPath("$.data.nextCursor").isString())
                .andExpect(jsonPath("$.data.nextCursor").value("42"));
        verify(ledger, only()).page(null, 0L, 100);
    }

    @Test
    void memberTokenReadsEmptyPageAtUpperBounds() throws Exception {
        when(ledger.page(ORDER_NO, Long.MAX_VALUE, 500)).thenReturn(new RefundPage(List.of(), null));

        successfulPage(get(PATH).header(TOKEN, MEMBER).param("orderNo", ORDER_NO)
                .param("cursor", "9223372036854775807").param("limit", "500"))
                .andExpect(jsonPath("$.data.items").isEmpty())
                .andExpect(jsonPath("$.data.nextCursor").doesNotExist());
        verify(ledger, only()).page(ORDER_NO, Long.MAX_VALUE, 500);
    }

    static Stream<MockHttpServletRequestBuilder> unauthorizedRequests() {
        return Stream.of(get(PATH),
                get(PATH).header(TOKEN, "x".repeat(32)),
                get(PATH).header(TOKEN, ORDER, ORDER),
                get(PATH).header(TOKEN, ORDER, MEMBER),
                get(PATH).header(TOKEN, "x".repeat(32)).param("limit", "0"));
    }

    @ParameterizedTest
    @MethodSource("unauthorizedRequests")
    void rejectsUnauthorizedRequestsBeforeValidation(MockHttpServletRequestBuilder request) throws Exception {
        mvc.perform(request).andExpect(status().isForbidden()).andExpect(content().string(""));
        verifyNoInteractions(ledger);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", ORDER})
    void emptyConfigurationDeniesAccess(String token) throws Exception {
        controller("", "").perform(get(PATH).header(TOKEN, token))
                .andExpect(status().isForbidden()).andExpect(content().string(""));
        verifyNoInteractions(ledger);
    }

    static Stream<MockHttpServletRequestBuilder> invalidParameters() {
        return Stream.of(get(PATH).param("orderNo", ""),
                get(PATH).param("orderNo", "   "),
                get(PATH).param("orderNo", ORDER_NO + "3"),
                get(PATH).param("cursor", "-1"),
                get(PATH).param("cursor", "9223372036854775808"),
                get(PATH).param("limit", "0"),
                get(PATH).param("limit", "501"),
                get(PATH).param("limit", "abc"));
    }

    @ParameterizedTest
    @MethodSource("invalidParameters")
    void rejectsInvalidParameters(MockHttpServletRequestBuilder request) throws Exception {
        mvc.perform(request.header(TOKEN, ORDER))
                .andExpect(status().isBadRequest()).andExpect(content().string(""));
        verifyNoInteractions(ledger);
    }
}

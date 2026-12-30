package com.ecommerce.payment.controller;

import com.ecommerce.common.checkout.CheckoutV2;
import com.ecommerce.common.checkout.CheckoutV2.RefundPage;
import com.ecommerce.payment.service.RefundLedger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class CheckoutRefundControllerTest {
    private static final String ORDER = "O1".repeat(16);
    private static final String MEMBER = "M2".repeat(16);
    private final RefundLedger ledger = mock(RefundLedger.class);

    private MockMvc mvc(String orderToken, String memberToken) {
        return MockMvcBuilders.standaloneSetup(
                new CheckoutRefundController(ledger, orderToken, memberToken)).build();
    }

    @Test
    void orderTokenUsesDefaultsForOmittedParameters() throws Exception {
        assertPage(mvc(ORDER, MEMBER), get(CheckoutV2.REFUNDS).header(CheckoutV2.TOKEN, ORDER),
                null, 0L, 100, "72");
    }

    @Test
    void memberTokenAcceptsAllUpperBounds() throws Exception {
        String orderNo = "ORD1".repeat(8);
        assertPage(mvc(ORDER, MEMBER), get(CheckoutV2.REFUNDS).header(CheckoutV2.TOKEN, MEMBER)
                        .param("orderNo", orderNo).param("cursor", Long.toString(Long.MAX_VALUE))
                        .param("limit", "500"),
                orderNo, Long.MAX_VALUE, 500, "921");
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void soleConfiguredTokenWorksWithEmptyPagingParameters(boolean orderOnly) throws Exception {
        MockMvc client = orderOnly ? mvc(ORDER, "") : mvc("", MEMBER);
        assertPage(client, get(CheckoutV2.REFUNDS).header(CheckoutV2.TOKEN, orderOnly ? ORDER : MEMBER)
                .param("cursor", "").param("limit", ""), null, 0L, 100, "36");
    }

    private void assertPage(MockMvc client, MockHttpServletRequestBuilder request,
                            String orderNo, long cursor, int limit, String nextCursor) throws Exception {
        when(ledger.page(orderNo, cursor, limit)).thenReturn(new RefundPage(List.of(), nextCursor));
        client.perform(request)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.items").isArray())
                .andExpect(jsonPath("$.data.items").isEmpty())
                .andExpect(jsonPath("$.data.nextCursor").isString())
                .andExpect(jsonPath("$.data.nextCursor").value(nextCursor));
        verify(ledger).page(orderNo, cursor, limit);
        verifyNoMoreInteractions(ledger);
    }

    @Test
    void missingTokenIsForbidden() throws Exception {
        assertForbidden(mvc(ORDER, MEMBER), get(CheckoutV2.REFUNDS));
    }

    @Test
    void wrongTokenIsForbidden() throws Exception {
        assertForbidden(mvc(ORDER, MEMBER), get(CheckoutV2.REFUNDS).header(CheckoutV2.TOKEN, "X".repeat(32)));
    }

    @Test
    void duplicateValidTokenIsForbidden() throws Exception {
        assertForbidden(mvc(ORDER, MEMBER), get(CheckoutV2.REFUNDS).header(CheckoutV2.TOKEN, ORDER, ORDER));
    }

    @Test
    void emptyConfigurationDeniesAccess() throws Exception {
        assertForbidden(mvc("", ""), get(CheckoutV2.REFUNDS).header(CheckoutV2.TOKEN, ORDER));
    }

    @Test
    void authorizationPrecedesParameterValidation() throws Exception {
        assertForbidden(mvc(ORDER, MEMBER), get(CheckoutV2.REFUNDS)
                .param("orderNo", " ").param("cursor", "-1").param("limit", "501"));
    }

    private void assertForbidden(MockMvc client, MockHttpServletRequestBuilder request) throws Exception {
        client.perform(request).andExpect(status().isForbidden());
        verifyNoInteractions(ledger);
    }

    @ParameterizedTest
    @CsvSource({
            "orderNo, '   '",
            "orderNo, 123456789012345678901234567890123",
            "cursor, -1",
            "cursor, 00000000000000000001",
            "cursor, 9223372036854775808",
            "limit, abc",
            "limit, 01",
            "limit, 0",
            "limit, 501"
    })
    void invalidParameterIsRejectedBeforeLedgerAccess(String name, String value) throws Exception {
        mvc(ORDER, MEMBER).perform(get(CheckoutV2.REFUNDS).header(CheckoutV2.TOKEN, ORDER).param(name, value))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(ledger);
    }
}

package com.ecommerce.payment.controller;

import com.ecommerce.common.checkout.CheckoutV2.RefundPage;
import com.ecommerce.payment.service.RefundLedger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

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
    private static final String ORDER = "order-refund-test-token-0123456789";
    private static final String MEMBER = "member-refund-test-token-9876543210";

    private final RefundLedger ledger = mock(RefundLedger.class);
    private final MockMvc mvc = controller(ORDER, MEMBER);

    private MockMvc controller(String order, String member) {
        return MockMvcBuilders.standaloneSetup(new CheckoutRefundController(ledger, order, member)).build();
    }

    @Test
    void orderCanReadWithoutFilters() throws Exception {
        assertPage(mvc, get(PATH).header(TOKEN, ORDER), null, 0L, 100);
    }

    @Test
    void emptyPaginationUsesDefaults() throws Exception {
        assertPage(mvc, get(PATH).header(TOKEN, MEMBER).param("cursor", "").param("limit", ""),
                null, 0L, 100);
    }

    @Test
    void memberCanReadAtUpperBounds() throws Exception {
        String orderNo = "A".repeat(32);
        assertPage(mvc, get(PATH).header(TOKEN, MEMBER).param("orderNo", orderNo)
                .param("cursor", "9223372036854775807").param("limit", "500"),
                orderNo, Long.MAX_VALUE, 500);
    }

    private void assertPage(MockMvc client, MockHttpServletRequestBuilder request,
                            String orderNo, long cursor, int limit) throws Exception {
        when(ledger.page(orderNo, cursor, limit)).thenReturn(new RefundPage(List.of(), "42"));
        client.perform(request)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.nextCursor").isString())
                .andExpect(jsonPath("$.data.nextCursor").value("42"));
        verify(ledger, only()).page(orderNo, cursor, limit);
    }

    @Test
    void rejectsMissingWrongAndRepeatedTokensBeforeValidation() throws Exception {
        mvc.perform(get(PATH)).andExpect(status().isForbidden());
        mvc.perform(get(PATH).header(TOKEN, "x".repeat(32)).param("limit", "501"))
                .andExpect(status().isForbidden());
        mvc.perform(get(PATH).header(TOKEN, ORDER, ORDER)).andExpect(status().isForbidden());
        mvc.perform(get(PATH).header(TOKEN, ORDER, MEMBER)).andExpect(status().isForbidden());
        verifyNoInteractions(ledger);
    }

    @Test
    void shortOrderTokenIsRejectedWhileMemberStillWorks() throws Exception {
        MockMvc client = controller("short", MEMBER);
        client.perform(get(PATH).header(TOKEN, "short")).andExpect(status().isForbidden());
        verifyNoInteractions(ledger);
        assertPage(client, get(PATH).header(TOKEN, MEMBER), null, 0L, 100);
    }

    @ParameterizedTest
    @CsvSource({
            "orderNo, '   '",
            "orderNo, 123456789012345678901234567890123",
            "cursor, -1",
            "cursor, 00000000000000000000",
            "cursor, 9223372036854775808",
            "limit, 01",
            "limit, 0",
            "limit, 501"
    })
    void rejectsInvalidParameterWithoutReadingLedger(String name, String value) throws Exception {
        mvc.perform(get(PATH).header(TOKEN, ORDER).param(name, value))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(ledger);
    }
}

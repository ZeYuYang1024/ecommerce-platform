package com.ecommerce.payment.controller;

import com.ecommerce.common.checkout.CheckoutV2.RefundPage;
import com.ecommerce.payment.service.RefundLedger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.util.List;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup;

class CheckoutRefundControllerTest {
    private static final String PATH = "/internal/checkout/v2/refunds";
    private static final String TOKEN = "X-Checkout-Token";
    private static final String ORDER = "o".repeat(32);
    private static final String MEMBER = "m".repeat(32);

    private final RefundLedger ledger = mock(RefundLedger.class);
    private final MockMvc mvc = controller(ORDER, MEMBER);

    private MockMvc controller(String order, String member) {
        return standaloneSetup(new CheckoutRefundController(ledger, order, member)).build();
    }

    private void expectPage(MockHttpServletRequestBuilder request, String orderNo, long cursor, int limit)
            throws Exception {
        when(ledger.page(orderNo, cursor, limit)).thenReturn(new RefundPage(List.of(), "123"));
        mvc.perform(request)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.nextCursor").isString())
                .andExpect(jsonPath("$.data.nextCursor").value("123"));
        verify(ledger).page(orderNo, cursor, limit);
        verifyNoMoreInteractions(ledger);
    }

    @Test
    void orderTokenUsesDefaultPagination() throws Exception {
        expectPage(get(PATH).header(TOKEN, ORDER), null, 0L, 100);
    }

    @Test
    void emptyPaginationUsesDefaults() throws Exception {
        expectPage(get(PATH).header(TOKEN, ORDER).param("cursor", "").param("limit", ""), null, 0L, 100);
    }

    @Test
    void memberTokenAcceptsUpperBounds() throws Exception {
        String orderNo = "1".repeat(32);
        expectPage(get(PATH).header(TOKEN, MEMBER).param("orderNo", orderNo)
                .param("cursor", Long.toString(Long.MAX_VALUE)).param("limit", "500"),
                orderNo, Long.MAX_VALUE, 500);
    }

    private void expectForbidden(MockMvc target, MockHttpServletRequestBuilder request) throws Exception {
        target.perform(request).andExpect(status().isForbidden());
        verifyNoInteractions(ledger);
    }

    @Test
    void rejectsMissingWrongAndRepeatedHeaders() throws Exception {
        expectForbidden(mvc, get(PATH));
        expectForbidden(mvc, get(PATH).header(TOKEN, "x".repeat(32)));
        expectForbidden(mvc, get(PATH).header(TOKEN, ORDER, ORDER));
    }

    @Test
    void authenticatesBeforeValidatingParameters() throws Exception {
        expectForbidden(mvc, get(PATH).param("cursor", "invalid").param("limit", "0"));
    }

    @Test
    void rejectsMatchingShortConfigurationForEitherCaller() throws Exception {
        expectForbidden(controller("short", MEMBER), get(PATH).header(TOKEN, "short"));
        expectForbidden(controller(ORDER, "short"), get(PATH).header(TOKEN, "short"));
    }

    @ParameterizedTest
    @CsvSource({
            "orderNo, '   '",
            "orderNo, 123456789012345678901234567890123",
            "cursor, abc",
            "cursor, 9223372036854775808",
            "limit, 0",
            "limit, 501"
    })
    void rejectsInvalidParameters(String name, String value) throws Exception {
        mvc.perform(get(PATH).header(TOKEN, ORDER).param(name, value))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(ledger);
    }
}

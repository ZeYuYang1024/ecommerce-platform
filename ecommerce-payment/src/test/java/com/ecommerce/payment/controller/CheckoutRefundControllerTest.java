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
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup;

class CheckoutRefundControllerTest {
    private static final String PATH = "/internal/checkout/v2/refunds";
    private static final String TOKEN = "X-Checkout-Token";
    private static final String ORDER_TOKEN = "o".repeat(32);
    private static final String MEMBER_TOKEN = "m".repeat(32);
    private static final String WRONG_TOKEN = "w".repeat(32);
    private static final String ORDER_NO = "1234567890".repeat(3) + "12";

    private final RefundLedger ledger = mock(RefundLedger.class);
    private final MockMvc mvc = client(ORDER_TOKEN, MEMBER_TOKEN);

    private MockMvc client(String orderToken, String memberToken) {
        return standaloneSetup(new CheckoutRefundController(ledger, orderToken, memberToken)).build();
    }

    @Test
    void orderCallerGetsDefaultPage() throws Exception {
        var item = new RefundEvidence("P1", "R1", ORDER_NO, 1L, BigDecimal.TEN, BigDecimal.ONE,
                BigDecimal.ONE, RefundType.PARTIAL, "SUCCESS", Instant.EPOCH,
                List.of(new Association("request", 1L, null, 1, "V2")), "message");
        when(ledger.page(null, 0, 100)).thenReturn(new RefundPage(List.of(item), "42"));

        assertPage(mvc.perform(get(PATH).header(TOKEN, ORDER_TOKEN)), "42")
                .andExpect(jsonPath("$.data.items[0].refundNo").value("R1"));
        verify(ledger).page(null, 0, 100);
        verifyNoMoreInteractions(ledger);
    }

    @Test
    void memberCallerCanUseInclusiveUpperBounds() throws Exception {
        String cursor = Long.toString(Long.MAX_VALUE);
        when(ledger.page(ORDER_NO, Long.MAX_VALUE, 500)).thenReturn(new RefundPage(List.of(), cursor));

        assertPage(mvc.perform(get(PATH).header(TOKEN, MEMBER_TOKEN)
                .param("orderNo", ORDER_NO).param("cursor", cursor).param("limit", "500")), cursor)
                .andExpect(jsonPath("$.data.items").isEmpty());
        verify(ledger).page(ORDER_NO, Long.MAX_VALUE, 500);
        verifyNoMoreInteractions(ledger);
    }

    private ResultActions assertPage(ResultActions response, String cursor) throws Exception {
        return response.andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.message").value("success"))
                .andExpect(jsonPath("$.data.items").isArray())
                .andExpect(jsonPath("$.data.nextCursor").isString())
                .andExpect(jsonPath("$.data.nextCursor").value(cursor));
    }

    @Test
    void rejectsMissingToken() throws Exception {
        assertForbidden(get(PATH));
    }

    @Test
    void rejectsWrongToken() throws Exception {
        assertForbidden(get(PATH).header(TOKEN, WRONG_TOKEN));
    }

    @Test
    void rejectsRepeatedValidToken() throws Exception {
        assertForbidden(get(PATH).header(TOKEN, ORDER_TOKEN, ORDER_TOKEN));
    }

    @Test
    void rejectsRequestsWhenNeitherTokenIsConfigured() throws Exception {
        client("", "").perform(get(PATH).header(TOKEN, ORDER_TOKEN)).andExpect(status().isForbidden());
        verifyNoInteractions(ledger);
    }

    @Test
    void checksCredentialsBeforeValidatingParameters() throws Exception {
        assertForbidden(get(PATH).header(TOKEN, WRONG_TOKEN).param("limit", "501"));
    }

    private void assertForbidden(MockHttpServletRequestBuilder request) throws Exception {
        mvc.perform(request).andExpect(status().isForbidden());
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
    void rejectsInvalidPageParameter(String name, String value) throws Exception {
        mvc.perform(get(PATH).header(TOKEN, ORDER_TOKEN).param(name, value))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(ledger);
    }
}

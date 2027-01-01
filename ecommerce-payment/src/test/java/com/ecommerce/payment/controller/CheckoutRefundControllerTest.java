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
    private static final String ORDER = "a".repeat(32);
    private static final String MEMBER = "b".repeat(32);

    private final RefundLedger ledger = mock(RefundLedger.class);

    private MockMvc mvc(String orderToken, String memberToken) {
        return MockMvcBuilders.standaloneSetup(
                new CheckoutRefundController(ledger, orderToken, memberToken)).build();
    }

    @Test
    void orderTokenReadsEvidenceWithDefaultPagination() throws Exception {
        var link = new Association("request-1", 73L, null, 1, "AFTER_SALE");
        var evidence = new RefundEvidence("pay-1", "refund-2", "order-3", 42L,
                new BigDecimal("50.00"), new BigDecimal("12.50"), new BigDecimal("25.00"),
                RefundType.PARTIAL, "SUCCESS", Instant.EPOCH, List.of(link), "{}");
        when(ledger.page(null, 0, 100)).thenReturn(new RefundPage(List.of(evidence), "81"));

        mvc(ORDER, "").perform(get(PATH).header(TOKEN, ORDER))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.message").value("success"))
                .andExpect(jsonPath("$.data.items").isArray())
                .andExpect(jsonPath("$.data.items.length()").value(1))
                .andExpect(jsonPath("$.data.items[0].paymentNo").value("pay-1"))
                .andExpect(jsonPath("$.data.items[0].refundNo").value("refund-2"))
                .andExpect(jsonPath("$.data.items[0].orderNo").value("order-3"))
                .andExpect(jsonPath("$.data.items[0].userId").value(42))
                .andExpect(jsonPath("$.data.items[0].paidAmount").value(50.0))
                .andExpect(jsonPath("$.data.items[0].refundAmount").value(12.5))
                .andExpect(jsonPath("$.data.items[0].cumulativeRefundAmount").value(25.0))
                .andExpect(jsonPath("$.data.items[0].refundType").value("PARTIAL"))
                .andExpect(jsonPath("$.data.items[0].refundStatus").value("SUCCESS"))
                .andExpect(jsonPath("$.data.items[0].associations[0].afterSaleId").value(73))
                .andExpect(jsonPath("$.data.nextCursor").isString())
                .andExpect(jsonPath("$.data.nextCursor").value("81"));
        verify(ledger, only()).page(null, 0, 100);
    }

    @Test
    void memberTokenAcceptsMaximumOrderLengthCursorAndLimit() throws Exception {
        String orderNo = "9".repeat(32);
        String cursor = Long.toString(Long.MAX_VALUE);
        when(ledger.page(orderNo, Long.MAX_VALUE, 500)).thenReturn(new RefundPage(List.of(), cursor));

        mvc("", MEMBER).perform(get(PATH).header(TOKEN, MEMBER)
                        .param("orderNo", orderNo).param("cursor", cursor).param("limit", "500"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.message").value("success"))
                .andExpect(jsonPath("$.data.items").isArray())
                .andExpect(jsonPath("$.data.items").isEmpty())
                .andExpect(jsonPath("$.data.nextCursor").isString())
                .andExpect(jsonPath("$.data.nextCursor").value(cursor));
        verify(ledger, only()).page(orderNo, Long.MAX_VALUE, 500);
    }

    private void assertForbidden(MockMvc mvc, MockHttpServletRequestBuilder request) throws Exception {
        mvc.perform(request).andExpect(status().isForbidden());
        verifyNoInteractions(ledger);
    }

    @Test
    void rejectsMissingWrongAndDuplicateHeaders() throws Exception {
        var mvc = mvc(ORDER, MEMBER);
        assertForbidden(mvc, get(PATH));
        assertForbidden(mvc, get(PATH).header(TOKEN, "c".repeat(32)));
        assertForbidden(mvc, get(PATH).header(TOKEN, ORDER, ORDER));
    }

    @Test
    void rejectsRequestsWhenBothTokensAreUnconfigured() throws Exception {
        var mvc = mvc("", "");
        assertForbidden(mvc, get(PATH).header(TOKEN, ORDER));
        assertForbidden(mvc, get(PATH).header(TOKEN, ""));
    }

    @Test
    void checksAuthorizationBeforeValidatingParameters() throws Exception {
        assertForbidden(mvc(ORDER, MEMBER), get(PATH).param("cursor", "-1").param("limit", "0"));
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
    void rejectsInvalidParametersWithoutReadingLedger(String name, String value) throws Exception {
        mvc(ORDER, "").perform(get(PATH).header(TOKEN, ORDER).param(name, value))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(ledger);
    }
}

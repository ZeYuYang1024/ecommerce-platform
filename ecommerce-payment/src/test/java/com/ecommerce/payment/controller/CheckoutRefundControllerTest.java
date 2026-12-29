package com.ecommerce.payment.controller;

import com.ecommerce.common.checkout.CheckoutV2.Association;
import com.ecommerce.common.checkout.CheckoutV2.RefundEvidence;
import com.ecommerce.common.checkout.CheckoutV2.RefundPage;
import com.ecommerce.common.checkout.CheckoutV2.RefundType;
import com.ecommerce.payment.service.RefundLedger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.stream.Stream;

import static org.hamcrest.Matchers.nullValue;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class CheckoutRefundControllerTest {
    private static final String PATH = "/internal/checkout/v2/refunds";
    private static final String TOKEN = "X-Checkout-Token";
    private static final String ORDER = "order123order123order123order123";
    private static final String MEMBER = "member12member12member12member12";
    private static final String ORDER_NO = "O".repeat(32);

    private final RefundLedger ledger = mock(RefundLedger.class);

    private MockMvc mvc(String order, String member) {
        return MockMvcBuilders.standaloneSetup(new CheckoutRefundController(ledger, order, member)).build();
    }

    static Stream<Arguments> callers() {
        return Stream.of(Arguments.of(ORDER, MEMBER, ORDER), Arguments.of(ORDER, MEMBER, MEMBER),
                Arguments.of(ORDER, "", ORDER), Arguments.of("", MEMBER, MEMBER));
    }

    @ParameterizedTest
    @MethodSource("callers")
    void defaultsReturnRefundEvidenceAndStringCursor(String order, String member, String token) throws Exception {
        var amount = new BigDecimal("12.50");
        var evidence = new RefundEvidence("P100", "R101", ORDER_NO, 7L, new BigDecimal("50.00"),
                amount, amount, RefundType.PARTIAL, "SUCCESS", Instant.parse("2026-01-01T00:00:00Z"),
                List.of(new Association("after-sale-42", 42L, null, 1, "AFTER_SALE")), "Refund successful");
        when(ledger.page(null, 0L, 100)).thenReturn(new RefundPage(List.of(evidence), "123"));

        mvc(order, member).perform(get(PATH).header(TOKEN, token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.message").value("success"))
                .andExpect(jsonPath("$.data.items.length()").value(1))
                .andExpect(jsonPath("$.data.items[0].refundNo").value("R101"))
                .andExpect(jsonPath("$.data.items[0].orderNo").value(ORDER_NO))
                .andExpect(jsonPath("$.data.items[0].refundAmount").value(12.50))
                .andExpect(jsonPath("$.data.items[0].associations[0].afterSaleId").value(42))
                .andExpect(jsonPath("$.data.nextCursor").isString())
                .andExpect(jsonPath("$.data.nextCursor").value("123"));
        verify(ledger, only()).page(null, 0L, 100);
    }

    @ParameterizedTest
    @ValueSource(strings = {ORDER, MEMBER})
    void maximumBoundsReturnEmptyLastPage(String token) throws Exception {
        when(ledger.page(ORDER_NO, Long.MAX_VALUE, 500)).thenReturn(new RefundPage(List.of(), null));

        mvc(ORDER, MEMBER).perform(get(PATH).header(TOKEN, token).param("orderNo", ORDER_NO)
                        .param("cursor", "9223372036854775807").param("limit", "500"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.message").value("success"))
                .andExpect(jsonPath("$.data.items").isArray())
                .andExpect(jsonPath("$.data.items").isEmpty())
                .andExpect(jsonPath("$.data.nextCursor").hasJsonPath())
                .andExpect(jsonPath("$.data.nextCursor").value(nullValue()));
        verify(ledger, only()).page(ORDER_NO, Long.MAX_VALUE, 500);
    }

    @Test
    void rejectsMissingWrongAndRepeatedTokensBeforeValidatingParameters() throws Exception {
        var mvc = mvc(ORDER, MEMBER);
        String wrong = "x".repeat(32);
        mvc.perform(get(PATH)).andExpect(status().isForbidden());
        mvc.perform(get(PATH).header(TOKEN, wrong)).andExpect(status().isForbidden());
        mvc.perform(get(PATH).header(TOKEN, MEMBER, MEMBER)).andExpect(status().isForbidden());
        mvc.perform(get(PATH).header(TOKEN, wrong).param("limit", "invalid")).andExpect(status().isForbidden());
        verifyNoInteractions(ledger);
    }

    @Test
    void emptyConfigurationDeniesAccess() throws Exception {
        var mvc = mvc("", "");
        mvc.perform(get(PATH).header(TOKEN, ORDER)).andExpect(status().isForbidden());
        mvc.perform(get(PATH).header(TOKEN, "")).andExpect(status().isForbidden());
        verifyNoInteractions(ledger);
    }

    static Stream<Arguments> invalidParameters() {
        return Stream.of(Arguments.of("orderNo", "   "), Arguments.of("orderNo", ORDER_NO + "1"),
                Arguments.of("cursor", "-1"), Arguments.of("cursor", "9223372036854775808"),
                Arguments.of("limit", "0"), Arguments.of("limit", "501"), Arguments.of("limit", "abc"));
    }

    @ParameterizedTest
    @MethodSource("invalidParameters")
    void rejectsInvalidParameters(String name, String value) throws Exception {
        mvc(ORDER, MEMBER).perform(get(PATH).header(TOKEN, ORDER).param(name, value))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(ledger);
    }
}

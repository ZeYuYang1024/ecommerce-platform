package com.ecommerce.payment.controller;

import com.ecommerce.common.checkout.CheckoutV2.Association;
import com.ecommerce.common.checkout.CheckoutV2.RefundEvidence;
import com.ecommerce.common.checkout.CheckoutV2.RefundPage;
import com.ecommerce.common.checkout.CheckoutV2.RefundType;
import com.ecommerce.payment.service.RefundLedger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.stream.Stream;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup;

class CheckoutRefundControllerTest {
    private static final String PATH = "/internal/checkout/v2/refunds";
    private static final String HEADER = "X-Checkout-Token";
    private static final String ORDER = "o".repeat(32);
    private static final String MEMBER = "m".repeat(32);
    private static final String WRONG = "w".repeat(32);

    private static final String ORDER_NO = "A".repeat(32);

    private final RefundLedger ledger = mock(RefundLedger.class);

    private MockMvc mvc(String orderToken, String memberToken) {
        return standaloneSetup(new CheckoutRefundController(ledger, orderToken, memberToken)).build();
    }

    @Test
    void orderScansAllRefundsWithDefaults() throws Exception {
        when(ledger.page(null, 0L, 100)).thenReturn(new RefundPage(List.of(), "123"));

        assertPage(mvc(ORDER, MEMBER).perform(get(PATH).header(HEADER, ORDER)), "123");
        verify(ledger).page(null, 0L, 100);
        verifyNoMoreInteractions(ledger);
    }

    @Test
    void emptyPaginationParametersUseDefaults() throws Exception {
        when(ledger.page(null, 0L, 100)).thenReturn(new RefundPage(List.of(), "123"));

        assertPage(mvc(ORDER, MEMBER).perform(get(PATH).header(HEADER, ORDER)
                .param("cursor", "").param("limit", "")), "123");
        verify(ledger).page(null, 0L, 100);
        verifyNoMoreInteractions(ledger);
    }

    @Test
    void memberQueriesOrderAtMaximumLengthAndPageSize() throws Exception {
        String orderNo = "1".repeat(32);
        when(ledger.page(orderNo, 42L, 500)).thenReturn(new RefundPage(List.of(), "678"));

        assertPage(mvc(ORDER, MEMBER).perform(get(PATH).header(HEADER, MEMBER)
                .param("orderNo", orderNo).param("cursor", "42").param("limit", "500")), "678");
        verify(ledger).page(orderNo, 42L, 500);
        verifyNoMoreInteractions(ledger);
    }

    @Test
    void memberScansAllRefundsWithDefaults() throws Exception {
        when(ledger.page(null, 0L, 100)).thenReturn(new RefundPage(List.of(), "123"));

        assertPage(mvc(ORDER, MEMBER).perform(get(PATH).header(HEADER, MEMBER)), "123");
        verify(ledger).page(null, 0L, 100);
        verifyNoMoreInteractions(ledger);
    }

    private static List<String> callerTokens() {
        return List.of(ORDER, MEMBER);
    }

    @ParameterizedTest
    @MethodSource("callerTokens")
    void acceptsMaximumBoundsAndReturnsLastPage(String token) throws Exception {
        when(ledger.page(ORDER_NO, Long.MAX_VALUE, 500)).thenReturn(new RefundPage(List.of(), null));

        mvc(ORDER, MEMBER).perform(get(PATH).header(HEADER, token).param("orderNo", ORDER_NO)
                        .param("cursor", Long.toString(Long.MAX_VALUE)).param("limit", "500"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.items").isArray())
                .andExpect(jsonPath("$.data.items").isEmpty())
                .andExpect(jsonPath("$.data.nextCursor").doesNotExist());
        verify(ledger).page(ORDER_NO, Long.MAX_VALUE, 500);
        verifyNoMoreInteractions(ledger);
    }

    @ParameterizedTest
    @MethodSource("callerTokens")
    void returnsEvidenceAndAdvancingStringCursor(String token) throws Exception {
        var link = new Association("request-1", 7L, null, 1, "V2");
        var evidence = new RefundEvidence("payment-1", "refund-1", ORDER_NO, 42L,
                BigDecimal.TEN, BigDecimal.ONE, BigDecimal.ONE, RefundType.PARTIAL,
                "SUCCESS", Instant.parse("2026-01-01T00:00:00Z"), List.of(link), "{}");
        when(ledger.page(ORDER_NO, 17L, 1)).thenReturn(new RefundPage(List.of(evidence), "23"));

        mvc(ORDER, MEMBER).perform(get(PATH).header(HEADER, token).param("orderNo", ORDER_NO)
                        .param("cursor", "17").param("limit", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.items.length()").value(1))
                .andExpect(jsonPath("$.data.items[0].refundNo").value("refund-1"))
                .andExpect(jsonPath("$.data.items[0].orderNo").value(ORDER_NO))
                .andExpect(jsonPath("$.data.items[0].associations[0].requestKey").value("request-1"))
                .andExpect(jsonPath("$.data.nextCursor").isString())
                .andExpect(jsonPath("$.data.nextCursor").value("23"));
        verify(ledger).page(ORDER_NO, 17L, 1);
        verifyNoMoreInteractions(ledger);
    }

    private void assertPage(ResultActions response, String nextCursor) throws Exception {
        response.andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.message").value("success"))
                .andExpect(jsonPath("$.data.items").isArray())
                .andExpect(jsonPath("$.data.items").isEmpty())
                .andExpect(jsonPath("$.data.nextCursor").isString())
                .andExpect(jsonPath("$.data.nextCursor").value(nextCursor));
    }

    @Test
    void missingToken() throws Exception {
        assertForbidden(get(PATH));
    }

    @Test
    void wrongToken() throws Exception {
        assertForbidden(get(PATH).header(HEADER, WRONG));
    }

    @Test
    void duplicateValidHeaders() throws Exception {
        assertForbidden(get(PATH).header(HEADER, ORDER, ORDER));
    }

    @Test
    void mixedValidHeaders() throws Exception {
        assertForbidden(get(PATH).header(HEADER, ORDER, MEMBER));
    }

    private static List<Arguments> singleTokenConfigurations() {
        return List.of(Arguments.of(ORDER, "", ORDER), Arguments.of("", MEMBER, MEMBER));
    }

    @ParameterizedTest
    @MethodSource("singleTokenConfigurations")
    void acceptsSoleConfiguredToken(String order, String member, String token) throws Exception {
        when(ledger.page(null, 0L, 100)).thenReturn(new RefundPage(List.of(), "123"));

        assertPage(mvc(order, member).perform(get(PATH).header(HEADER, token)), "123");
        verify(ledger).page(null, 0L, 100);
        verifyNoMoreInteractions(ledger);
    }

    private static Stream<Arguments> invalidTokenConfigurations() {
        return Stream.of("x".repeat(31), "x".repeat(257),
                        "x".repeat(16) + "," + "x".repeat(15),
                        "x".repeat(16) + " " + "x".repeat(15))
                .flatMap(invalid -> Stream.of(
                        Arguments.of(invalid, MEMBER, invalid, MEMBER),
                        Arguments.of(ORDER, invalid, invalid, ORDER)));
    }

    @ParameterizedTest
    @MethodSource("invalidTokenConfigurations")
    void rejectsMatchingInvalidTokenButAcceptsOtherCaller(String order, String member,
                                                         String invalid, String valid) throws Exception {
        MockMvc client = mvc(order, member);
        client.perform(get(PATH).header(HEADER, invalid)).andExpect(status().isForbidden());
        verifyNoInteractions(ledger);

        when(ledger.page(null, 0L, 100)).thenReturn(new RefundPage(List.of(), "123"));
        assertPage(client.perform(get(PATH).header(HEADER, valid)), "123");
        verify(ledger).page(null, 0L, 100);
        verifyNoMoreInteractions(ledger);
    }

    private static List<Arguments> unconfiguredTokens() {
        return List.of(
                Arguments.of(ORDER, "", MEMBER),
                Arguments.of("", MEMBER, ORDER),
                Arguments.of(ORDER, "", ""),
                Arguments.of("", MEMBER, ""),
                Arguments.of("", "", ""));
    }

    @ParameterizedTest
    @MethodSource("unconfiguredTokens")
    void rejectsUnconfiguredCallerOrEmptyHeader(String order, String member, String token) throws Exception {
        mvc(order, member).perform(get(PATH).header(HEADER, token)).andExpect(status().isForbidden());
        verifyNoInteractions(ledger);
    }

    @Test
    void bothTokensUnconfigured() throws Exception {
        mvc("", "").perform(get(PATH).header(HEADER, ORDER)).andExpect(status().isForbidden());
        verifyNoInteractions(ledger);
    }

    @Test
    void authorizationPrecedesNumberValidation() throws Exception {
        assertForbidden(get(PATH).header(HEADER, WRONG).param("cursor", "invalid"));
    }

    private void assertForbidden(MockHttpServletRequestBuilder request) throws Exception {
        mvc(ORDER, MEMBER).perform(request).andExpect(status().isForbidden());
        verifyNoInteractions(ledger);
    }

    @ParameterizedTest
    @CsvSource({
            "orderNo,''",
            "orderNo,'   '",
            "orderNo,123456789012345678901234567890123",
            "cursor,invalid",
            "cursor,00000000000000000001",
            "cursor,-1",
            "cursor,9223372036854775808",
            "limit,01",
            "limit,abc",
            "limit,0",
            "limit,501"
    })
    void invalidParameterWithValidToken(String name, String value) throws Exception {
        mvc(ORDER, MEMBER).perform(get(PATH).header(HEADER, MEMBER).param(name, value))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(ledger);
    }
}

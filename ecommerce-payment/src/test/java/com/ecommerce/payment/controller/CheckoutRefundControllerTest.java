package com.ecommerce.payment.controller;

import com.ecommerce.common.checkout.CheckoutV2.Association;
import com.ecommerce.common.checkout.CheckoutV2.RefundEvidence;
import com.ecommerce.common.checkout.CheckoutV2.RefundPage;
import com.ecommerce.common.checkout.CheckoutV2.RefundType;
import com.ecommerce.common.config.JacksonConfig;
import com.ecommerce.common.exception.GlobalExceptionHandler;
import com.ecommerce.payment.service.RefundLedger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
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
    void firstPageMatchesSharedContract() throws Exception {
        var link = new Association("req1", 41L, "manual1", 2, "V2");
        var evidence = new RefundEvidence("P1", "R1", "O1", 17L,
                new BigDecimal("100.00"), new BigDecimal("12.34"), new BigDecimal("42.34"),
                RefundType.PARTIAL, "SUCCESS", Instant.parse("2026-01-02T03:04:05Z"),
                List.of(link), "refund confirmed");
        when(ledger.page(null, 0L, 100)).thenReturn(new RefundPage(List.of(evidence), "23"));

        assertSharedPage(get(PATH).header(HEADER, ORDER), "checkout-refund-page-v1.json");
        verify(ledger).page(null, 0L, 100);
        verifyNoMoreInteractions(ledger);
    }

    @Test
    void fullRefundTerminalPageMatchesSharedContract() throws Exception {
        var link = new Association("O2", null, null, null, "COMPENSATION");
        var amount = new BigDecimal("100.00");
        var evidence = new RefundEvidence("P2", "R2", "O2", 18L, amount, amount, amount,
                RefundType.FULL, "SUCCESS", Instant.parse("2026-01-03T03:04:05Z"),
                List.of(link), "{\"refundNo\":\"R2\",\"orderNo\":\"O2\",\"refundType\":\"FULL\"}");
        when(ledger.page(null, 23L, 100)).thenReturn(new RefundPage(List.of(evidence), null));

        assertSharedPage(get(PATH).header(HEADER, ORDER).param("cursor", "23").param("limit", "100"),
                "checkout-refund-full-terminal-v1.json");
        verify(ledger).page(null, 23L, 100);
        verifyNoMoreInteractions(ledger);
    }

    @Test
    void multiLinkTerminalPageMatchesSharedContract() throws Exception {
        var evidence = new RefundEvidence(
                "payA", "R3", "A", 701L,
                new BigDecimal("17.00"), new BigDecimal("10.00"), new BigDecimal("17.00"),
                RefundType.FULL, "SUCCESS", Instant.parse("2026-01-04T03:04:05Z"),
                List.of(new Association("A:third", null, "A:third", null, "MANUAL"),
                        new Association("A", null, null, null, "COMPENSATION"),
                        new Association("9:2", 9L, null, 2, "AFTER_SALE")),
                "{\"refundNo\":\"R3\",\"orderNo\":\"A\",\"refundAmount\":10,"
                        + "\"refundType\":\"FULL\",\"refundStatus\":\"SUCCESS\",\"idempotencyKey\":\"payment-refund:A:R3\","
                        + "\"refundAttempt\":0,\"cumulativeRefundAmount\":17,\"manualRefundKey\":\"A:third\"}");
        when(ledger.page("A", 2L, 2)).thenReturn(new RefundPage(List.of(evidence), null));

        assertSharedPage(get(PATH).header(HEADER, ORDER).param("orderNo", "A").param("cursor", "2").param("limit", "2"),
                "checkout-refund-multi-link-v1.json");
        verify(ledger).page("A", 2L, 2);
        verifyNoMoreInteractions(ledger);
    }

    @Test
    void lastPageMatchesSharedContract() throws Exception {
        when(ledger.page("O1", 23L, 100)).thenReturn(new RefundPage(List.of(), null));

        assertSharedPage(get(PATH).header(HEADER, ORDER)
                .param("orderNo", "O1").param("cursor", "23").param("limit", "100"),
                "checkout-refund-last-page-v1.json");
        verify(ledger).page("O1", 23L, 100);
        verifyNoMoreInteractions(ledger);
    }

    private void assertSharedPage(MockHttpServletRequestBuilder request, String filename) throws Exception {
        try (var context = new AnnotationConfigApplicationContext(JacksonConfig.class)) {
            var mapper = context.getBean(JsonMapper.class);
            var client = standaloneSetup(new CheckoutRefundController(ledger, ORDER, MEMBER))
                    .setMessageConverters(new JacksonJsonHttpMessageConverter(mapper))
                    .build();
            var body = client.perform(request)
                    .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
            var reader = mapper.reader().with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);
            var sample = new ClassPathResource("contracts/" + filename);
            var expected = reader.readTree(sample.getContentAsByteArray());
            var actual = reader.readTree(body);
            assertThat(expected.required("code")).isEqualTo(mapper.valueToTree(200));
            assertThat(actual.required("code")).isEqualTo(expected.required("code"));
            assertThat(actual.required("data")).isEqualTo(expected.required("data"));
            assertThat(actual).isEqualTo(expected);
        }
    }

    @Test
    void orderScansAllRefundsWithDefaults() throws Exception {
        when(ledger.page(null, 0L, 100)).thenReturn(new RefundPage(List.of(), "123"));

        assertPage(mvc(ORDER, MEMBER).perform(get(PATH).header(HEADER, ORDER)), "123");
        verify(ledger).page(null, 0L, 100);
        verifyNoMoreInteractions(ledger);
    }

    @Test
    void ledgerReadFailureReturnsServerErrorWithoutExposingDetails() throws Exception {
        String marker = "private-ledger-failure-4f83";
        when(ledger.page(null, 0L, 100)).thenThrow(new IllegalStateException(marker));
        MockMvc client = standaloneSetup(new CheckoutRefundController(ledger, ORDER, MEMBER))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();

        client.perform(get(PATH).header(HEADER, ORDER))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value(500))
                .andExpect(jsonPath("$.message").value("Internal server error"))
                .andExpect(jsonPath("$.data").doesNotExist())
                .andExpect(content().string(not(containsString(marker))));
        verify(ledger).page(null, 0L, 100);
        verifyNoMoreInteractions(ledger);
    }

    @Test
    void memberCanRetryFilteredQueryAtSameCursorAfterLedgerFailure() throws Exception {
        String marker = "private-member-ledger-failure";
        when(ledger.page(ORDER_NO, 17L, 1))
                .thenThrow(new IllegalStateException(marker))
                .thenReturn(singleRefundPage(ORDER_NO, "1", "23"));
        MockMvc client = standaloneSetup(new CheckoutRefundController(ledger, ORDER, MEMBER))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
        var request = get(PATH).header(HEADER, MEMBER)
                .param("orderNo", ORDER_NO).param("cursor", "17").param("limit", "1");

        client.perform(request)
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value(500))
                .andExpect(jsonPath("$.message").value("Internal server error"))
                .andExpect(jsonPath("$.data").doesNotExist())
                .andExpect(content().string(not(containsString(marker))));
        verify(ledger).page(ORDER_NO, 17L, 1);
        verifyNoMoreInteractions(ledger);

        assertSingleRefund(client.perform(request), ORDER_NO, "1", "23");
        verify(ledger, times(2)).page(ORDER_NO, 17L, 1);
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
    void acceptsNineteenDigitZeroPaddedCursorWithMinimumLimit() throws Exception {
        when(ledger.page(null, 1L, 1)).thenReturn(new RefundPage(List.of(), "2"));

        assertPage(mvc(ORDER, MEMBER).perform(get(PATH).header(HEADER, ORDER)
                .param("cursor", "0000000000000000001").param("limit", "1")), "2");
        verify(ledger).page(null, 1L, 1);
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

    private static List<Arguments> advancingCursorCases() {
        return List.of(
                Arguments.of(ORDER, 17L, "23"),
                Arguments.of(MEMBER, 17L, "23"),
                Arguments.of(ORDER, 9_007_199_254_740_993L, "9007199254740995"),
                Arguments.of(MEMBER, 9_007_199_254_740_993L, "9007199254740995"));
    }

    @ParameterizedTest
    @MethodSource("advancingCursorCases")
    void returnsEvidenceAndAdvancingStringCursor(String token, long cursor, String nextCursor) throws Exception {
        var link = new Association("request-1", 7L, null, 1, "V2");
        var evidence = new RefundEvidence("payment-1", "refund-1", ORDER_NO, 42L,
                new BigDecimal("10.75"), new BigDecimal("1.25"), new BigDecimal("3.50"), RefundType.PARTIAL,
                "SUCCESS", Instant.parse("2026-01-01T00:00:00Z"), List.of(link), "{}");
        when(ledger.page(ORDER_NO, cursor, 1)).thenReturn(new RefundPage(List.of(evidence), nextCursor));

        mvc(ORDER, MEMBER).perform(get(PATH).header(HEADER, token).param("orderNo", ORDER_NO)
                        .param("cursor", Long.toString(cursor)).param("limit", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.items.length()").value(1))
                .andExpect(jsonPath("$.data.items[0].paymentNo").value("payment-1"))
                .andExpect(jsonPath("$.data.items[0].refundNo").value("refund-1"))
                .andExpect(jsonPath("$.data.items[0].orderNo").value(ORDER_NO))
                .andExpect(jsonPath("$.data.items[0].userId").value(42))
                .andExpect(jsonPath("$.data.items[0].paidAmount").isNumber())
                .andExpect(jsonPath("$.data.items[0].paidAmount").value(10.75))
                .andExpect(jsonPath("$.data.items[0].refundAmount").isNumber())
                .andExpect(jsonPath("$.data.items[0].refundAmount").value(1.25))
                .andExpect(jsonPath("$.data.items[0].cumulativeRefundAmount").isNumber())
                .andExpect(jsonPath("$.data.items[0].cumulativeRefundAmount").value(3.50))
                .andExpect(jsonPath("$.data.items[0].refundType").value("PARTIAL"))
                .andExpect(jsonPath("$.data.items[0].refundStatus").value("SUCCESS"))
                .andExpect(jsonPath("$.data.items[0].associations[0].afterSaleId").value(7))
                .andExpect(jsonPath("$.data.items[0].associations[0].requestKey").value("request-1"))
                .andExpect(jsonPath("$.data.nextCursor").isString())
                .andExpect(jsonPath("$.data.nextCursor").value(nextCursor));
        verify(ledger).page(ORDER_NO, cursor, 1);
        verifyNoMoreInteractions(ledger);
    }

    @Test
    void isolatesAuthorizationFiltersAndResultsAcrossConsecutiveRequests() throws Exception {
        MockMvc client = mvc(ORDER, MEMBER);
        String otherOrder = "B".repeat(32);
        when(ledger.page(ORDER_NO, 17L, 1)).thenReturn(singleRefundPage(ORDER_NO, "1", "23"));
        when(ledger.page(null, 0L, 100)).thenReturn(singleRefundPage(otherOrder, "2", "45"));

        assertSingleRefund(client.perform(get(PATH).header(HEADER, ORDER)
                .param("orderNo", ORDER_NO).param("cursor", "17").param("limit", "1")),
                ORDER_NO, "1", "23");
        verify(ledger).page(ORDER_NO, 17L, 1);
        verifyNoMoreInteractions(ledger);

        client.perform(get(PATH))
                .andExpect(status().isForbidden())
                .andExpect(content().string(""));
        verifyNoMoreInteractions(ledger);

        assertSingleRefund(client.perform(get(PATH).header(HEADER, MEMBER)), otherOrder, "2", "45");
        verify(ledger).page(null, 0L, 100);
        verifyNoMoreInteractions(ledger);
    }

    private static RefundPage singleRefundPage(String orderNo, String id, String nextCursor) {
        var link = new Association("request-" + id, 7L, null, 1, "V2");
        var evidence = new RefundEvidence("payment-" + id, "refund-" + id, orderNo, 42L,
                BigDecimal.TEN, BigDecimal.ONE, BigDecimal.ONE, RefundType.PARTIAL,
                "SUCCESS", Instant.parse("2026-01-01T00:00:00Z"), List.of(link), "{}");
        return new RefundPage(List.of(evidence), nextCursor);
    }

    private static void assertSingleRefund(ResultActions response, String orderNo, String id,
                                           String nextCursor) throws Exception {
        response.andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.items.length()").value(1))
                .andExpect(jsonPath("$.data.items[0].refundNo").value("refund-" + id))
                .andExpect(jsonPath("$.data.items[0].orderNo").value(orderNo))
                .andExpect(jsonPath("$.data.items[0].associations.length()").value(1))
                .andExpect(jsonPath("$.data.items[0].associations[0].requestKey").value("request-" + id))
                .andExpect(jsonPath("$.data.nextCursor").isString())
                .andExpect(jsonPath("$.data.nextCursor").value(nextCursor));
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
    void missingTokenTakesPrecedenceOverInvalidParameters() throws Exception {
        assertForbidden(get(PATH).param("orderNo", " ").param("cursor", "invalid").param("limit", "0"));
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

    private static List<Arguments> mixedValidAndWrongTokens() {
        return List.of(Arguments.of(ORDER, WRONG), Arguments.of(WRONG, ORDER),
                Arguments.of(MEMBER, WRONG), Arguments.of(WRONG, MEMBER));
    }

    @ParameterizedTest
    @MethodSource("mixedValidAndWrongTokens")
    void rejectsMixedValidAndWrongTokensBeforePaginationValidation(String first, String second) throws Exception {
        assertForbidden(get(PATH).header(HEADER, first, second));
        assertForbidden(get(PATH).header(HEADER, first, second).param("cursor", "17", "17"));
        assertForbidden(get(PATH).header(HEADER, first, second).param("cursor", "17", "23"));
        assertForbidden(get(PATH).header(HEADER, first, second).param("limit", "1", "1"));
        assertForbidden(get(PATH).header(HEADER, first, second).param("limit", "1", "2"));
    }

    @Test
    void rejectsCommaJoinedTokensInOneHeader() throws Exception {
        assertForbidden(get(PATH).header(HEADER, ORDER + "," + MEMBER));
    }

    private static Stream<Arguments> invalidTokenConfigurations() {
        return Stream.of("s".repeat(31), "x".repeat(257), ORDER + "," + MEMBER, ORDER + " " + MEMBER)
                .flatMap(invalid -> Stream.of(
                        Arguments.of(invalid, MEMBER, invalid, MEMBER),
                        Arguments.of(ORDER, invalid, invalid, ORDER)));
    }

    @ParameterizedTest
    @MethodSource("invalidTokenConfigurations")
    void rejectsMatchingInvalidTokenButAcceptsOtherCaller(String order, String member,
                                                         String invalid, String valid) throws Exception {
        MockMvc client = mvc(order, member);
        client.perform(get(PATH).header(HEADER, invalid)).andExpect(status().isForbidden())
                .andExpect(content().bytes(new byte[0]));
        verifyNoInteractions(ledger);

        when(ledger.page(null, 0L, 100)).thenReturn(new RefundPage(List.of(), "123"));
        assertPage(client.perform(get(PATH).header(HEADER, valid)), "123");
        verify(ledger).page(null, 0L, 100);
        verifyNoMoreInteractions(ledger);
    }

    private static List<Arguments> singleTokenConfigurations() {
        String maxToken = "x".repeat(256);
        return List.of(Arguments.of(ORDER, "", ORDER), Arguments.of("", MEMBER, MEMBER),
                Arguments.of(maxToken, "", maxToken), Arguments.of("", maxToken, maxToken));
    }

    @ParameterizedTest
    @MethodSource("singleTokenConfigurations")
    void acceptsSoleConfiguredToken(String order, String member, String token) throws Exception {
        when(ledger.page(null, 0L, 100)).thenReturn(new RefundPage(List.of(), "123"));

        assertPage(mvc(order, member).perform(get(PATH).header(HEADER, token)), "123");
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
        mvc(order, member).perform(get(PATH).header(HEADER, token)).andExpect(status().isForbidden())
                .andExpect(content().bytes(new byte[0]));
        verifyNoInteractions(ledger);
    }

    @Test
    void bothTokensUnconfigured() throws Exception {
        mvc("", "").perform(get(PATH).header(HEADER, ORDER)).andExpect(status().isForbidden())
                .andExpect(content().bytes(new byte[0]));
        verifyNoInteractions(ledger);
    }

    @ParameterizedTest
    @CsvSource({
            "cursor,invalid",
            "limit,abc",
            "orderNo,123456789012345678901234567890123"
    })
    void authorizationPrecedesNumberValidation(String name, String value) throws Exception {
        assertForbidden(get(PATH).header(HEADER, WRONG).param(name, value));
    }

    private void assertForbidden(MockHttpServletRequestBuilder request) throws Exception {
        mvc(ORDER, MEMBER).perform(request).andExpect(status().isForbidden())
                .andExpect(content().bytes(new byte[0]));
        verifyNoInteractions(ledger);
    }

    @ParameterizedTest
    @CsvSource({
            "orderNo,''",
            "orderNo,'   '",
            "orderNo[],'   '",
            "orderNo,123456789012345678901234567890123",
            "cursor,invalid",
            "cursor,１２",
            "cursor,00000000000000000001",
            "cursor,-1",
            "cursor,9223372036854775808",
            "limit,01",
            "limit,abc",
            "limit,1٢",
            "limit,0",
            "limit,501"
    })
    void invalidParameterWithValidToken(String name, String value) throws Exception {
        mvc(ORDER, MEMBER).perform(get(PATH).header(HEADER, MEMBER).param(name, value))
                .andExpect(status().isBadRequest())
                .andExpect(content().bytes(new byte[0]));
        verifyNoInteractions(ledger);
    }

    @ParameterizedTest
    @CsvSource({
            "orderNo,A,A",
            "orderNo,A,B",
            "orderNo,'',B",
            "orderNo,A,''",
            "orderNo,'',''",
            "cursor,'',''",
            "limit,'',''",
            "cursor[],'',''",
            "limit[],'',''",
            "cursor,17,17",
            "cursor,17,23",
            "limit,1,1",
            "limit,1,2"
    })
    void rejectsRepeatedQueryParameterAfterAuthorization(String name, String first, String second)
            throws Exception {
        assertForbidden(get(PATH).param(name, first, second));

        mvc(ORDER, MEMBER).perform(get(PATH).header(HEADER, MEMBER).param(name, first, second))
                .andExpect(status().isBadRequest())
                .andExpect(content().bytes(new byte[0]));
        verifyNoInteractions(ledger);
    }

    private static Stream<Arguments> ambiguousAliases() {
        return Stream.of("orderNo", "cursor", "limit").flatMap(name ->
                Stream.of("2", "1", "").flatMap(second -> Stream.of(
                        Arguments.of(name + "[]", name + "[]", "1", second),
                        Arguments.of(name, name + "[]", "1", second))));
    }

    @ParameterizedTest
    @MethodSource("ambiguousAliases")
    @CsvSource({
            "cursor,cursor[],'',''",
            "limit,limit[],'',''",
            "orderNo,orderNo[],'',''",
            "orderNo,orderNo[],'',1",
            "orderNo[],orderNo,'',1",
            "cursor,cursor[],'',1",
            "cursor[],cursor,'',1",
            "limit,limit[],'',1",
            "limit[],limit,'',1"
    })
    void rejectsAmbiguousAliasesAfterAuthorization(String firstName, String secondName, String first, String second)
            throws Exception {
        var request = get(PATH).param(firstName, first).param(secondName, second);
        assertForbidden(request);

        mvc(ORDER, MEMBER).perform(request.header(HEADER, MEMBER))
                .andExpect(status().isBadRequest())
                .andExpect(content().bytes(new byte[0]));
        verifyNoInteractions(ledger);
    }

    @ParameterizedTest
    @CsvSource({"17,2,17,2", "'','',0,100"})
    void acceptsSingleAliases(String cursor, String limit, long offset, int size) throws Exception {
        when(ledger.page("A,B", offset, size)).thenReturn(new RefundPage(List.of(), "123"));

        assertPage(mvc(ORDER, MEMBER).perform(get(PATH).header(HEADER, ORDER)
                .param("orderNo[]", "A,B").param("cursor[]", cursor).param("limit[]", limit)), "123");
        verify(ledger).page("A,B", offset, size);
        verifyNoMoreInteractions(ledger);
    }

    @Test
    void preservesCommaInSingleOrderNumber() throws Exception {
        when(ledger.page("A,B", 0L, 100)).thenReturn(new RefundPage(List.of(), "123"));

        assertPage(mvc(ORDER, MEMBER).perform(get(PATH).header(HEADER, ORDER).param("orderNo", "A,B")), "123");
        verify(ledger).page("A,B", 0L, 100);
        verifyNoMoreInteractions(ledger);
    }
}

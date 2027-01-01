package com.ecommerce.coupon.checkout;

import com.ecommerce.common.checkout.CheckoutV2.Quote;
import com.ecommerce.common.checkout.CheckoutV2.QuoteRequest;
import com.ecommerce.common.config.JacksonConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup;

class CouponQuoteHttpTest {
    private static final String TOKEN = "q".repeat(32);
    private static final Map<String, String> OTHER_TOKENS = Map.of(
            "prepare", "p".repeat(32), "abort", "a".repeat(32),
            "get", "g".repeat(32), "outcome", "o".repeat(32),
            "seal", "s".repeat(32), "legacy", "l".repeat(32));
    private static final String BODY = """
            {"userId":7,"userCouponId":81,"originalTotal":40.35,
             "merchantSubtotals":{"23":28.01,"11":12.34}}
            """;

    private final CouponLedger ledger = mock(CouponLedger.class);
    private final CouponBranches branches = mock(CouponBranches.class);
    private final LegacyCoupons legacy = mock(LegacyCoupons.class);
    private final BranchController controller;
    private final MockMvc mvc;

    CouponQuoteHttpTest() {
        var env = new MockEnvironment().withProperty("checkout.v2.tokens.order-coupon-quote", TOKEN);
        OTHER_TOKENS.forEach((operation, token) ->
                env.setProperty("checkout.v2.tokens.order-coupon-" + operation, token));
        controller = new BranchController(new CheckoutAuth(env), ledger, branches, legacy);
        mvc = standaloneSetup(controller).build();
    }

    private ResultActions send(String body, String... tokens) throws Exception {
        return send(mvc, body, tokens);
    }

    private ResultActions send(MockMvc mvc, String body, String... tokens) throws Exception {
        var request = post("/internal/checkout/v2/coupons/quote")
                .contentType(MediaType.APPLICATION_JSON).content(body);
        for (String token : tokens) request.header("X-Checkout-Token", token);
        return mvc.perform(request);
    }

    @Test
    void bindsMerchantSubtotalsAndReturnsCompleteQuote() throws Exception {
        var expected = new QuoteRequest(7, 81, new BigDecimal("40.35"),
                Map.of(23L, new BigDecimal("28.01"), 11L, new BigDecimal("12.34")));
        var expiry = Instant.parse("2035-01-01T00:00:00Z");
        var quote = new Quote(expected, 42, "b".repeat(64), new BigDecimal("3.25"), expiry);
        when(ledger.quote(expected)).thenReturn(quote);

        var response = send(BODY, TOKEN)
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.message").value("success"))
                .andExpect(jsonPath("$.data.request.userId").value(7))
                .andExpect(jsonPath("$.data.request.userCouponId").value(81))
                .andExpect(jsonPath("$.data.request.originalTotal").value(40.35))
                .andExpect(jsonPath("$.data.request.merchantSubtotals.length()").value(2))
                .andExpect(jsonPath("$.data.request.merchantSubtotals['23']").value(28.01))
                .andExpect(jsonPath("$.data.request.merchantSubtotals['11']").value(12.34))
                .andExpect(jsonPath("$.data.templateId").value(42))
                .andExpect(jsonPath("$.data.ruleHash").value(quote.ruleHash()))
                .andExpect(jsonPath("$.data.discount").value(3.25))
                .andReturn().getResponse();
        var json = JsonMapper.builder().build();
        var validUntil = json.readTree(response.getContentAsByteArray()).at("/data/validUntil");
        assertEquals(expiry, json.treeToValue(validUntil, Instant.class));
        verify(ledger).quote(expected);
        verifyNoMoreInteractions(ledger, branches, legacy);
    }

    @Test
    void bindsAdjacentMerchantKeysAndReturnsLargeQuoteIdsAsStrings() throws Exception {
        try (var context = new AnnotationConfigApplicationContext(JacksonConfig.class)) {
            var mapper = context.getBean(JsonMapper.class);
            var platformMvc = standaloneSetup(controller)
                    .setMessageConverters(new JacksonJsonHttpMessageConverter(mapper))
                    .build();
            var expected = new QuoteRequest(9007199254740995L, 9007199254740997L, new BigDecimal("40.35"),
                    Map.of(9007199254740992L, new BigDecimal("28.01"), 9007199254740993L, new BigDecimal("12.34")));
            var quote = new Quote(expected, 9007199254740999L, "b".repeat(64),
                    new BigDecimal("3.25"), Instant.parse("2035-01-01T00:00:00Z"));
            when(ledger.quote(expected)).thenReturn(quote);

            var response = send(platformMvc, """
                    {"userId":"9007199254740995","userCouponId":"9007199254740997","originalTotal":40.35,
                     "merchantSubtotals":{"9007199254740992":28.01,"9007199254740993":12.34}}
                    """, TOKEN)
                    .andExpect(status().isOk())
                    .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                    .andReturn().getResponse();

            verify(ledger).quote(expected);
            verifyNoMoreInteractions(ledger, branches, legacy);
            var reader = mapper.reader().with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);
            assertEquals(reader.readTree("""
                    {"code":200,"message":"success","data":{
                      "request":{"userId":"9007199254740995","userCouponId":"9007199254740997","originalTotal":40.35,
                                 "merchantSubtotals":{"9007199254740992":28.01,"9007199254740993":12.34}},
                      "templateId":"9007199254740999",
                      "ruleHash":"bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb",
                      "discount":3.25,"validUntil":"2035-01-01T00:00:00Z"}}
                    """), reader.readTree(response.getContentAsByteArray()));
        }
    }

    static Stream<String> otherOperations() {
        return OTHER_TOKENS.keySet().stream();
    }

    @ParameterizedTest
    @MethodSource("otherOperations")
    void rejectsOtherOperationToken(String operation) throws Exception {
        send(BODY, OTHER_TOKENS.get(operation)).andExpect(status().isForbidden());
        verifyNoInteractions(ledger, branches, legacy);
    }

    @Test
    void rejectsMissingBlankRepeatedAndCombinedHeaders() throws Exception {
        send(BODY).andExpect(status().isForbidden());
        send(BODY, "   ").andExpect(status().isForbidden());
        send(BODY, TOKEN, TOKEN).andExpect(status().isForbidden());
        send(BODY, TOKEN + "," + TOKEN).andExpect(status().isForbidden());
        verifyNoInteractions(ledger, branches, legacy);
    }

    @Test
    void rejectsSubtotalsExceedingOriginalTotal() throws Exception {
        send(BODY.replace("40.35", "40.34"), TOKEN).andExpect(status().isBadRequest());
        verifyNoInteractions(ledger, branches, legacy);
    }
}

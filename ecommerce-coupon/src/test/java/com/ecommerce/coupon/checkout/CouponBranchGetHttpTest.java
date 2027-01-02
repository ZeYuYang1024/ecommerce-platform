package com.ecommerce.coupon.checkout;

import com.ecommerce.common.checkout.CheckoutV2.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup;

class CouponBranchGetHttpTest {
    private static final String KEY = "v2:Intent-1:COUPON";
    private static final String TOKEN = "g".repeat(32);
    private static final Map<String, String> OTHER_TOKENS = Map.of(
            "quote", "q".repeat(32), "prepare", "p".repeat(32),
            "abort", "a".repeat(32), "outcome", "o".repeat(32),
            "seal", "s".repeat(32), "legacy", "l".repeat(32));

    private final CouponBranches branches = mock(CouponBranches.class);
    private final CouponLedger ledger = mock(CouponLedger.class);
    private final LegacyCoupons legacy = mock(LegacyCoupons.class);
    private final MockMvc mvc;

    CouponBranchGetHttpTest() {
        var env = new MockEnvironment().withProperty("checkout.v2.tokens.order-coupon-get", TOKEN);
        OTHER_TOKENS.forEach((operation, token) ->
                env.setProperty("checkout.v2.tokens.order-coupon-" + operation, token));
        mvc = standaloneSetup(new BranchController(new CheckoutAuth(env), ledger, branches, legacy)).build();
    }

    private ResultActions send(String key, String... tokens) throws Exception {
        var request = get("/internal/checkout/v2/branches/{key}", key);
        for (String token : tokens) request.header("X-Checkout-Token", token);
        return mvc.perform(request);
    }

    @Test
    void returnsCompleteHeldReceiptForExactKey() throws Exception {
        var identity = new Identity(2, KEY, "Intent-1", "order1", 701, Asset.COUPON, "901", "b".repeat(64));
        var discount = new BigDecimal("3.27");
        var usedAt = Instant.parse("2035-01-01T01:02:03.123456789Z");
        when(branches.get(KEY)).thenReturn(new Receipt(identity, State.HELD, "OK", "receipt1",
                42L, discount, usedAt, null));

        var response = send(KEY, TOKEN)
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.message").value("success"))
                .andExpect(jsonPath("$.data.identity.protocol").value(2))
                .andExpect(jsonPath("$.data.identity.branchKey").value(KEY))
                .andExpect(jsonPath("$.data.identity.intentId").value("Intent-1"))
                .andExpect(jsonPath("$.data.identity.orderNo").value("order1"))
                .andExpect(jsonPath("$.data.identity.userId").value(701))
                .andExpect(jsonPath("$.data.identity.asset").value("COUPON"))
                .andExpect(jsonPath("$.data.identity.resourceId").value("901"))
                .andExpect(jsonPath("$.data.identity.payloadHash").value(identity.payloadHash()))
                .andExpect(jsonPath("$.data.state").value("HELD"))
                .andExpect(jsonPath("$.data.code").value("OK"))
                .andExpect(jsonPath("$.data.receiptNo").value("receipt1"))
                .andExpect(jsonPath("$.data.templateId").value(42))
                .andReturn().getResponse();
        var json = JsonMapper.builder().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();
        var data = json.readTree(response.getContentAsByteArray()).path("data");
        assertTrue(data.path("discount").isNumber());
        assertEquals(discount, data.path("discount").decimalValue());
        assertEquals(usedAt, json.treeToValue(data.path("usedAt"), Instant.class));
        assertTrue(data.path("decisionVersion").isNull());
        verify(branches).get(KEY);
        verifyNoMoreInteractions(branches, ledger, legacy);
    }

    @Test
    void mapsMissingBranchToNotFound() throws Exception {
        String missing = "v2:unknown:COUPON";
        when(branches.get(missing)).thenThrow(new ResponseStatusException(HttpStatus.NOT_FOUND));

        send(missing, TOKEN).andExpect(status().isNotFound());
        verify(branches).get(missing);
        verifyNoMoreInteractions(branches, ledger, legacy);
    }

    static Stream<String> otherOperations() {
        return OTHER_TOKENS.keySet().stream();
    }

    @ParameterizedTest
    @MethodSource("otherOperations")
    void rejectsOtherOperationBeforeLookup(String operation) throws Exception {
        send(KEY, OTHER_TOKENS.get(operation)).andExpect(status().isForbidden());
        verifyNoInteractions(branches, ledger, legacy);
    }

    @Test
    void rejectsMissingBlankRepeatedAndCombinedHeadersBeforeLookup() throws Exception {
        send(KEY).andExpect(status().isForbidden());
        send(KEY, "   ").andExpect(status().isForbidden());
        send(KEY, TOKEN, TOKEN).andExpect(status().isForbidden());
        send(KEY, TOKEN + "," + TOKEN).andExpect(status().isForbidden());
        verifyNoInteractions(branches, ledger, legacy);
    }
}

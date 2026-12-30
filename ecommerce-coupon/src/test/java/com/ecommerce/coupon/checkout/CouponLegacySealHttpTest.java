package com.ecommerce.coupon.checkout;

import com.ecommerce.common.checkout.CheckoutV2;
import com.ecommerce.common.checkout.CheckoutV2.Asset;
import com.ecommerce.common.checkout.CheckoutV2.LegacyCommand;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.util.List;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup;

class CouponLegacySealHttpTest {
    private static final String SEAL = "s".repeat(32);
    private static final List<String> OTHER_OPERATIONS =
            List.of("quote", "prepare", "abort", "get", "outcome", "legacy");
    // legacy-v1 includes the coupon ID both as the resource and as the source coupon ID.
    private static final String HASH = CheckoutV2.hash(
            List.of("legacy-v1", "A", "701", "g", "COUPON", "901", "901"));
    private static final String BODY = """
            {"orderNo":"A","userId":701,"generation":"g","asset":"COUPON",
             "resourceId":"901","payloadHash":"%s"}
            """;

    private final CouponLedger ledger = mock(CouponLedger.class);
    private final CouponBranches branches = mock(CouponBranches.class);
    private final LegacyCoupons legacy = mock(LegacyCoupons.class);
    private final MockMvc mvc;

    CouponLegacySealHttpTest() {
        var env = new MockEnvironment().withProperty("checkout.v2.tokens.order-coupon-seal", SEAL);
        for (String operation : OTHER_OPERATIONS) {
            env.setProperty("checkout.v2.tokens.order-coupon-" + operation, token(operation));
        }
        mvc = standaloneSetup(new BranchController(new CheckoutAuth(env), ledger, branches, legacy)).build();
    }

    private static String token(String operation) {
        return operation.substring(0, 1).repeat(32);
    }

    private ResultActions send(String hash, String... tokens) throws Exception {
        var request = post("/internal/checkout/v2/legacy/seal")
                .contentType(MediaType.APPLICATION_JSON).content(BODY.formatted(hash));
        for (String token : tokens) request.header("X-Checkout-Token", token);
        return mvc.perform(request);
    }

    @Test
    void sealsOnceWithDedicatedToken() throws Exception {
        var command = new LegacyCommand("A", 701, "g", Asset.COUPON, "901", HASH);
        when(legacy.seal(command)).thenReturn(command);

        send(HASH, SEAL).andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(content().json("""
                        {"code":200,"message":"success","data":%s}
                        """.formatted(BODY.formatted(HASH)), JsonCompareMode.STRICT));

        verify(legacy).seal(command);
        verifyNoMoreInteractions(legacy, ledger, branches);
    }

    @Test
    void rejectsTokensForOtherOperations() throws Exception {
        for (String operation : OTHER_OPERATIONS) {
            send(HASH, token(operation)).andExpect(status().isForbidden());
        }
        verifyNoInteractions(legacy, ledger, branches);
    }

    @Test
    void rejectsMissingBlankRepeatedAndCombinedHeaders() throws Exception {
        send(HASH).andExpect(status().isForbidden());
        send(HASH, "   ").andExpect(status().isForbidden());
        send(HASH, SEAL, SEAL).andExpect(status().isForbidden());
        send(HASH, SEAL + "," + SEAL).andExpect(status().isForbidden());
        verifyNoInteractions(legacy, ledger, branches);
    }

    @Test
    void rejectsMalformedDigestWithValidToken() throws Exception {
        send("g".repeat(64), SEAL).andExpect(status().isBadRequest());
        verifyNoInteractions(legacy, ledger, branches);
    }
}

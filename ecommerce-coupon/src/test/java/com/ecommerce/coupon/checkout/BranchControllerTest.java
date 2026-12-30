package com.ecommerce.coupon.checkout;

import com.ecommerce.common.checkout.CheckoutV2.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.http.MediaType;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;
import java.util.Set;

import static com.ecommerce.common.checkout.CheckoutV2.identify;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup;

class BranchControllerTest {
    private static final String PREPARE_TOKEN = "p".repeat(32);
    private static final String ABORT_TOKEN = "a".repeat(32);
    private static final String OUTCOME_TOKEN = "o".repeat(32);
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Quote QUOTE = new Quote(
            new QuoteRequest(701, 901, new BigDecimal("20"), Map.of(7L, BigDecimal.TEN)),
            1, "b".repeat(64), new BigDecimal("3"), Instant.parse("2035-01-01T00:00:00Z"));
    private static final Identity IDENTITY = identify("intent1", "order1", 701, null, QUOTE);
    private static final Prepare PREPARE = new Prepare(IDENTITY, null, QUOTE);
    private static final Abort ABORT = new Abort(IDENTITY, 2);
    private static final Outcome OUTCOME = new Outcome("order1", "intent1", 701, 3, Target.PAID,
            true, false, false, 901L, 200, new BigDecimal("17"), null, BigDecimal.ZERO, false, Set.of());

    private enum Route {
        PREPARE_BRANCH("/internal/checkout/v2/branches/{key}/prepare", PREPARE_TOKEN, PREPARE),
        ABORT_BRANCH("/internal/checkout/v2/branches/{key}/abort", ABORT_TOKEN, ABORT),
        APPLY_OUTCOME("/internal/checkout/v2/outcomes/{orderNo}", OUTCOME_TOKEN, OUTCOME);

        final String path;
        final String token;
        final Object body;

        Route(String path, String token, Object body) {
            this.path = path;
            this.token = token;
            this.body = body;
        }
    }

    private final CouponBranches branches = mock(CouponBranches.class);
    private final CouponLedger ledger = mock(CouponLedger.class);
    private final LegacyCoupons legacy = mock(LegacyCoupons.class);
    private final CheckoutAuth auth = new CheckoutAuth(new MockEnvironment()
            .withProperty("checkout.v2.tokens.order-coupon-prepare", PREPARE_TOKEN)
            .withProperty("checkout.v2.tokens.order-coupon-abort", ABORT_TOKEN)
            .withProperty("checkout.v2.tokens.order-coupon-outcome", OUTCOME_TOKEN));
    private final MockMvc mvc = standaloneSetup(new BranchController(auth, ledger, branches, legacy)).build();

    private ResultActions send(Route route, boolean mismatch, String... tokens) throws Exception {
        String variable = route == Route.APPLY_OUTCOME
                ? (mismatch ? "order2" : OUTCOME.orderNo())
                : (mismatch ? "v2:intent2:COUPON" : IDENTITY.branchKey());
        var request = post(route.path, variable).contentType(MediaType.APPLICATION_JSON)
                .content(JSON.writeValueAsBytes(route.body));
        for (String token : tokens) request.header("X-Checkout-Token", token);
        return mvc.perform(request);
    }

    @ParameterizedTest
    @EnumSource(Route.class)
    void forwardsMatchingRequestOnce(Route route) throws Exception {
        send(route, false, route.token).andExpect(status().isOk());
        switch (route) {
            case PREPARE_BRANCH -> verify(branches).prepare(PREPARE);
            case ABORT_BRANCH -> verify(branches).abort(ABORT);
            case APPLY_OUTCOME -> verify(branches).apply(OUTCOME);
        }
        verifyNoMoreInteractions(branches, ledger, legacy);
    }

    @ParameterizedTest
    @EnumSource(Route.class)
    void rejectsConflictingPath(Route route) throws Exception {
        send(route, true, route.token).andExpect(status().isConflict());
        verifyNoInteractions(branches, ledger, legacy);
    }

    @ParameterizedTest
    @EnumSource(Route.class)
    void rejectsOtherOperationsBeforeCheckingPath(Route route) throws Exception {
        for (Route other : Route.values()) {
            if (other == route) continue;
            send(route, false, other.token).andExpect(status().isForbidden());
            send(route, true, other.token).andExpect(status().isForbidden());
        }
        verifyNoInteractions(branches, ledger, legacy);
    }

    @ParameterizedTest
    @EnumSource(Route.class)
    void rejectsMissingBlankRepeatedAndCombinedHeaders(Route route) throws Exception {
        send(route, false).andExpect(status().isForbidden());
        send(route, false, "   ").andExpect(status().isForbidden());
        send(route, false, route.token, route.token).andExpect(status().isForbidden());
        send(route, false, route.token + "," + route.token).andExpect(status().isForbidden());
        verifyNoInteractions(branches, ledger, legacy);
    }
}

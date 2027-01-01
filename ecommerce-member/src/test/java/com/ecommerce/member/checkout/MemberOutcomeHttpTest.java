package com.ecommerce.member.checkout;

import com.ecommerce.common.checkout.CheckoutV2.*;
import com.ecommerce.common.result.Result;
import com.ecommerce.member.client.CheckoutOrders;
import com.ecommerce.member.client.CheckoutPayments;
import com.ecommerce.member.client.OrderClient;
import com.ecommerce.member.service.MemberOrderPaymentService;
import com.ecommerce.member.service.RefundCompensationService;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import tools.jackson.databind.ObjectMapper;

import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.util.List;
import java.util.Set;
import java.util.Map;
import java.util.stream.Stream;

import static com.ecommerce.common.checkout.CheckoutV2.identify;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.*;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class MemberOutcomeHttpTest {
    private static final String PATH = "/internal/checkout/v2/outcomes/{orderNo}";
    private static final String HEADER = "X-Checkout-Token";
    private static final String INBOUND = "I".repeat(32);
    private static final String PREPARE = "P".repeat(32);
    private static final String LATEST = "L".repeat(32);
    private static final String SOURCE = "S".repeat(32);
    private static final String REFUND = "R".repeat(32);

    private final MemberLedger ledger = mock(MemberLedger.class);
    private final CheckoutOrders orders = mock(CheckoutOrders.class);
    private final CheckoutPayments payments = mock(CheckoutPayments.class);
    private final OrderClient legacy = mock(OrderClient.class);
    private final MemberOrderPaymentService benefits = mock(MemberOrderPaymentService.class);
    private final RefundCompensationService compensation = mock(RefundCompensationService.class);
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final Object[] dependencies = {ledger, orders, payments, legacy, benefits, compensation, db};
    private final ObjectMapper json = new ObjectMapper();
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        var env = new MockEnvironment()
                .withProperty("checkout.v2.tokens.order-member-outcome", INBOUND)
                .withProperty("checkout.v2.tokens.order-member-prepare", PREPARE)
                .withProperty("checkout.v2.tokens.member-order-outcome", LATEST)
                .withProperty("checkout.v2.tokens.member-order-source", SOURCE)
                .withProperty("checkout.v2.tokens.member-payment-refund", REFUND);
        var request = (HttpServletRequest) Proxy.newProxyInstance(HttpServletRequest.class.getClassLoader(),
                new Class<?>[]{HttpServletRequest.class}, (proxy, method, args) -> {
                    var current = (ServletRequestAttributes) RequestContextHolder.currentRequestAttributes();
                    return method.invoke(current.getRequest(), args);
                });
        var driver = new CheckoutDriver(env, request, ledger, orders, payments, legacy, benefits, compensation, db, json);
        mvc = MockMvcBuilders.standaloneSetup(driver).build();
    }

    private static Outcome paid(long revision) {
        return new Outcome("order1", "intent1", 42L, revision, Target.PAID,
                true, false, false, null, 100, new BigDecimal("10.00"), null,
                new BigDecimal("0.00"), false, Set.of());
    }

    private MockHttpServletRequestBuilder request(String orderNo, Outcome body, String... tokens) {
        var request = post(PATH, orderNo).contentType(APPLICATION_JSON).content(json.writeValueAsBytes(body));
        for (String token : tokens) {
            request.header(HEADER, token);
        }
        return request;
    }

    static Stream<Arguments> rejectedHeaders() {
        return Stream.of(Arguments.of("missing", new String[0]),
                Arguments.of("unknown", new String[]{"X".repeat(32)}),
                Arguments.of("prepare", new String[]{PREPARE}),
                Arguments.of("duplicate", new String[]{INBOUND, INBOUND}));
    }

    @ParameterizedTest(name = "rejects {0} token")
    @MethodSource("rejectedHeaders")
    void rejectsBeforeBusinessCalls(String scenario, String[] tokens) throws Exception {
        mvc.perform(request("order1", paid(2), tokens)).andExpect(status().isForbidden());
        verifyNoInteractions(dependencies);
    }

    @Test
    void mismatchedPathStopsBeforeLatestLookup() throws Exception {
        mvc.perform(request("order2", paid(2), INBOUND)).andExpect(status().isConflict());
        verifyNoInteractions(dependencies);
    }

    @Test
    void staleRevisionStopsAfterLatestLookup() throws Exception {
        when(orders.outcome("order1", LATEST)).thenReturn(Result.ok(paid(2)));

        mvc.perform(request("order1", paid(1), INBOUND)).andExpect(status().isConflict());

        verify(orders).outcome("order1", LATEST);
        verifyNoMoreInteractions(dependencies);
    }

    @Test
    void currentCommittedOutcomeAppliesPointsOnceAndReturnsAck() throws Exception {
        var outcome = paid(2);
        var id = identify("intent1", "order1", 42L, new Points("ORDER_DEDUCTION", 100), null);
        var source = new Source("order1", 42L, Origin.V2, Phase.ACCEPTED, null,
                "intent1", Decision.COMMIT, 1L, Map.of(Asset.POINTS, id.payloadHash()), null, 100);
        var ack = new Ack("order1", "intent1", 42L, Asset.POINTS, 2L, "receipt1");
        when(orders.outcome("order1", LATEST)).thenReturn(Result.ok(outcome));
        when(orders.source("order1", SOURCE)).thenReturn(Result.ok(source));
        when(payments.refunds("order1", null, 100, REFUND)).thenReturn(Result.ok(new RefundPage(List.of(), null)));
        when(ledger.apply(outcome, List.of())).thenReturn(ack);

        var response = mvc.perform(request("order1", outcome, INBOUND))
                .andExpect(status().isOk()).andReturn().getResponse();
        var result = json.readTree(response.getContentAsByteArray());
        assertEquals(200, result.get("code").asInt());
        assertEquals(ack, json.treeToValue(result.get("data"), Ack.class));

        var calls = inOrder(orders, payments, ledger);
        calls.verify(orders).outcome("order1", LATEST);
        calls.verify(orders).source("order1", SOURCE);
        calls.verify(payments).refunds("order1", null, 100, REFUND);
        calls.verify(ledger).apply(outcome, List.of());
        verifyNoMoreInteractions(dependencies);
    }
}

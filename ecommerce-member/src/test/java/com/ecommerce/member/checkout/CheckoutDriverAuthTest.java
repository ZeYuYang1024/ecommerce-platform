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
import java.util.Arrays;
import java.util.Map;
import java.util.stream.Stream;

import static com.ecommerce.common.checkout.CheckoutV2.identify;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.*;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class CheckoutDriverAuthTest {
    private static final String PATH = "/internal/checkout/v2/branches/{key}";
    private static final String HEADER = "X-Checkout-Token";
    private static final String SOURCE_TOKEN = "S".repeat(32);
    private static final Points POINTS = new Points("ORDER_DEDUCTION", 100);
    private static final Identity ID = identify("intent1", "order1", 42L, POINTS, null);
    private static final Prepare PREPARE = new Prepare(ID, POINTS, null);
    private static final Abort ABORT = new Abort(ID, 1L);
    private static final Receipt HELD = new Receipt(ID, State.HELD, "OK", "receipt1", null, null, null, null);

    private enum Operation {
        PREPARE("P"), ABORT("A"), GET("G");

        final String token;

        Operation(String letter) {
            token = letter.repeat(32);
        }
    }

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
                .withProperty("checkout.v2.tokens.order-member-prepare", Operation.PREPARE.token)
                .withProperty("checkout.v2.tokens.order-member-abort", Operation.ABORT.token)
                .withProperty("checkout.v2.tokens.order-member-get", Operation.GET.token)
                .withProperty("checkout.v2.tokens.member-order-source", SOURCE_TOKEN);
        var request = (HttpServletRequest) Proxy.newProxyInstance(HttpServletRequest.class.getClassLoader(),
                new Class<?>[]{HttpServletRequest.class}, (proxy, method, args) -> {
                    var current = (ServletRequestAttributes) RequestContextHolder.currentRequestAttributes();
                    return method.invoke(current.getRequest(), args);
                });
        var driver = new CheckoutDriver(env, request, ledger, orders, payments, legacy, benefits, compensation, db, json);
        mvc = MockMvcBuilders.standaloneSetup(driver).build();
    }

    private MockHttpServletRequestBuilder request(Operation operation) {
        return switch (operation) {
            case PREPARE -> post(PATH + "/prepare", ID.branchKey()).contentType(APPLICATION_JSON)
                    .content(json.writeValueAsBytes(PREPARE));
            case ABORT -> post(PATH + "/abort", ID.branchKey()).contentType(APPLICATION_JSON)
                    .content(json.writeValueAsBytes(ABORT));
            case GET -> get(PATH, ID.branchKey());
        };
    }

    private void stubSource(Decision decision, long version) {
        var source = new Source(ID.orderNo(), ID.userId(), Origin.V2, Phase.ACCEPTED, null,
                ID.intentId(), decision, version, Map.of(Asset.POINTS, ID.payloadHash()), null, POINTS.points());
        when(orders.source(ID.orderNo(), SOURCE_TOKEN)).thenReturn(Result.ok(source));
    }

    private void assertSuccess(Operation operation, Receipt expected) throws Exception {
        var response = mvc.perform(request(operation).header(HEADER, operation.token))
                .andExpect(status().isOk()).andReturn().getResponse();
        var result = json.readTree(response.getContentAsByteArray());
        assertEquals(200, result.get("code").asInt());
        assertEquals(expected, json.treeToValue(result.get("data"), Receipt.class));
    }

    @Test
    void prepareHoldsPointsForOpenOrder() throws Exception {
        stubSource(Decision.OPEN, 0L);
        when(ledger.prepare(PREPARE)).thenReturn(HELD);

        assertSuccess(Operation.PREPARE, HELD);

        var calls = inOrder(orders, ledger);
        calls.verify(orders).source(ID.orderNo(), SOURCE_TOKEN);
        calls.verify(ledger).prepare(PREPARE);
        verifyNoMoreInteractions(dependencies);
    }

    @Test
    void abortSealsBranchAtDecisionVersion() throws Exception {
        stubSource(Decision.ABORT, ABORT.decisionVersion());
        var receipt = new Receipt(ID, State.ABORTED, "OK", "receipt1", null, null, null, ABORT.decisionVersion());
        when(ledger.abort(ABORT)).thenReturn(receipt);

        assertSuccess(Operation.ABORT, receipt);

        var calls = inOrder(orders, ledger);
        calls.verify(orders).source(ID.orderNo(), SOURCE_TOKEN);
        calls.verify(ledger).abort(ABORT);
        verifyNoMoreInteractions(dependencies);
    }

    @Test
    void getReadsExistingReceiptOnly() throws Exception {
        when(ledger.get(ID.branchKey())).thenReturn(HELD);

        assertSuccess(Operation.GET, HELD);

        verify(ledger).get(ID.branchKey());
        verifyNoMoreInteractions(dependencies);
    }

    static Stream<Arguments> rejectedHeaders() {
        return Arrays.stream(Operation.values()).flatMap(op -> Stream.concat(
                Arrays.stream(Operation.values()).filter(other -> other != op)
                        .map(other -> Arguments.of(op, other.name(), new String[]{other.token})),
                Stream.of(Arguments.of(op, "missing", new String[0]),
                        Arguments.of(op, "duplicate", new String[]{op.token, op.token}),
                        Arguments.of(op, "unknown", new String[]{"X".repeat(32)}))));
    }

    @ParameterizedTest(name = "{0} rejects {1} token")
    @MethodSource("rejectedHeaders")
    void rejectsBeforeBusinessCalls(Operation operation, String scenario, String[] tokens) throws Exception {
        var request = request(operation);
        for (String token : tokens) {
            request.header(HEADER, token);
        }
        mvc.perform(request).andExpect(status().isForbidden());
        verifyNoInteractions(dependencies);
    }
}

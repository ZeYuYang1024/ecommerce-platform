package com.ecommerce.member.checkout;

import com.ecommerce.common.checkout.CheckoutV2.*;
import com.ecommerce.member.client.CheckoutOrders;
import com.ecommerce.member.client.CheckoutPayments;
import com.ecommerce.member.client.OrderClient;
import com.ecommerce.member.service.MemberOrderPaymentService;
import com.ecommerce.member.service.RefundCompensationService;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.lang.reflect.Proxy;

import static com.ecommerce.common.checkout.CheckoutV2.identify;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class MemberBranchRecoveryHttpTest {
    private static final String TOKEN = "G".repeat(32);
    private static final Identity ID = identify("intent1", "order1", 42L, new Points("ORDER_DEDUCTION", 100), null);

    private final MemberLedger ledger = mock(MemberLedger.class);
    private final CheckoutOrders orders = mock(CheckoutOrders.class);
    private final CheckoutPayments payments = mock(CheckoutPayments.class);
    private final OrderClient legacy = mock(OrderClient.class);
    private final MemberOrderPaymentService benefits = mock(MemberOrderPaymentService.class);
    private final RefundCompensationService compensation = mock(RefundCompensationService.class);
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final ObjectMapper json = new ObjectMapper();
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        var env = new MockEnvironment()
                .withProperty("checkout.v2.tokens.order-member-get", TOKEN);
        var request = (HttpServletRequest) Proxy.newProxyInstance(HttpServletRequest.class.getClassLoader(),
                new Class<?>[]{HttpServletRequest.class}, (proxy, method, args) -> {
                    var current = (ServletRequestAttributes) RequestContextHolder.currentRequestAttributes();
                    return method.invoke(current.getRequest(), args);
                });
        var driver = new CheckoutDriver(env, request, ledger, orders, payments, legacy, benefits, compensation, db, json);
        mvc = MockMvcBuilders.standaloneSetup(driver).build();
    }

    private MockHttpServletRequestBuilder query() {
        return get("/internal/checkout/v2/branches/{key}", ID.branchKey()).header("X-Checkout-Token", TOKEN);
    }

    private void verifySingleLookup() {
        verify(ledger).get(ID.branchKey());
        verifyNoMoreInteractions(ledger);
        verifyNoInteractions(orders, payments, legacy, benefits, compensation, db);
    }

    private static void assertInteger(long expected, JsonNode actual) {
        assertTrue(actual.isIntegralNumber());
        assertEquals(expected, actual.longValue());
    }

    @Test
    void missingBranchReturnsEmptyNotFound() throws Exception {
        when(ledger.get(ID.branchKey())).thenReturn(null);

        var response = mvc.perform(query()).andExpect(status().isNotFound()).andReturn().getResponse();

        assertEquals(0, response.getContentAsByteArray().length);
        verifySingleLookup();
    }

    @Test
    void abortedBranchReturnsOriginalReceiptAndDecisionVersion() throws Exception {
        var receipt = new Receipt(ID, State.ABORTED, "POINTS_INSUFFICIENT",
                "b10972d9-2873-4d31-9c26-77ff8a20ed9f", null, null, null, 7L);
        when(ledger.get(ID.branchKey())).thenReturn(receipt);

        var response = mvc.perform(query()).andExpect(status().isOk()).andReturn().getResponse();

        var result = json.readTree(response.getContentAsByteArray());
        assertInteger(200, result.get("code"));
        var data = result.get("data");
        var identity = data.get("identity");
        assertInteger(ID.protocol(), identity.get("protocol"));
        assertEquals(ID.branchKey(), identity.get("branchKey").stringValue());
        assertEquals(ID.intentId(), identity.get("intentId").stringValue());
        assertEquals(ID.orderNo(), identity.get("orderNo").stringValue());
        assertInteger(ID.userId(), identity.get("userId"));
        assertEquals(ID.asset().name(), identity.get("asset").stringValue());
        assertEquals(ID.resourceId(), identity.get("resourceId").stringValue());
        assertEquals(ID.payloadHash(), identity.get("payloadHash").stringValue());
        assertEquals("ABORTED", data.get("state").stringValue());
        assertEquals(receipt.code(), data.get("code").stringValue());
        assertEquals(receipt.receiptNo(), data.get("receiptNo").stringValue());
        assertInteger(receipt.decisionVersion(), data.get("decisionVersion"));
        verifySingleLookup();
    }
}

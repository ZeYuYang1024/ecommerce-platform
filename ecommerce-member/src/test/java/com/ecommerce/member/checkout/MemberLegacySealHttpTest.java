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
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import tools.jackson.databind.ObjectMapper;

import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class MemberLegacySealHttpTest {
    private static final String SEAL = "s".repeat(32);
    private static final String LEGACY = "l".repeat(32);
    private static final String SOURCE = "o".repeat(32);

    private final MemberLedger ledger = mock(MemberLedger.class);
    private final CheckoutOrders orders = mock(CheckoutOrders.class);
    private final CheckoutPayments payments = mock(CheckoutPayments.class);
    private final OrderClient legacy = mock(OrderClient.class);
    private final MemberOrderPaymentService benefits = mock(MemberOrderPaymentService.class);
    private final RefundCompensationService compensation = mock(RefundCompensationService.class);
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final ObjectMapper json = new ObjectMapper();
    private MockMvc mvc;
    private LegacyCommand command;

    @BeforeEach
    void setup() throws Exception {
        var digest = MessageDigest.getInstance("SHA-256");
        for (String field : List.of("legacy-v1", "O1", "42", "g1", "POINTS", "42", "10")) {
            byte[] bytes = field.getBytes(UTF_8);
            digest.update((bytes.length + ":").getBytes(UTF_8));
            digest.update(bytes);
        }
        command = new LegacyCommand("O1", 42, "g1", Asset.POINTS, "42", HexFormat.of().formatHex(digest.digest()));
        var env = new MockEnvironment()
                .withProperty("checkout.v2.tokens.order-member-seal", SEAL)
                .withProperty("checkout.v2.tokens.order-member-legacy", LEGACY)
                .withProperty("checkout.v2.tokens.member-order-source", SOURCE);
        var request = mock(HttpServletRequest.class);
        when(request.getHeaders(anyString())).thenAnswer(call -> {
            var attributes = (ServletRequestAttributes) RequestContextHolder.currentRequestAttributes();
            return attributes.getRequest().getHeaders(call.getArgument(0, String.class));
        });
        mvc = MockMvcBuilders.standaloneSetup(new CheckoutDriver(env, request, ledger, orders,
                payments, legacy, benefits, compensation, db, json)).build();
    }

    private Source source(Phase phase, String generation, int points) {
        return new Source("O1", 42, Origin.LEGACY, phase, generation, null, null, null,
                Map.of(Asset.POINTS, command.payloadHash()), null, points);
    }

    private ResultActions seal(String... tokens) throws Exception {
        var request = post("/internal/checkout/v2/legacy/seal")
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(command));
        for (String token : tokens) {
            request.header("X-Checkout-Token", token);
        }
        return mvc.perform(request);
    }

    @Test
    void sealsFailedOrderAfterCheckingSource() throws Exception {
        when(orders.source("O1", SOURCE)).thenReturn(Result.ok(source(Phase.FAILED, "g1", 10)));
        var response = seal(SEAL).andExpect(status().isOk()).andReturn().getResponse();
        var body = json.readTree(response.getContentAsByteArray());
        assertEquals(200, body.get("code").intValue());
        assertEquals(json.readTree(json.writeValueAsBytes(command)), body.get("data"));
        var sequence = inOrder(orders, ledger);
        sequence.verify(orders).source("O1", SOURCE);
        sequence.verify(ledger).legacy(command, null);
        verifyNoMoreInteractions(orders, ledger, payments, legacy, benefits, compensation, db);
    }

    private void forbidden(String... tokens) throws Exception {
        seal(tokens).andExpect(status().isForbidden());
        verifyNoInteractions(orders, ledger, payments, legacy, benefits, compensation, db);
    }

    @Test
    void rejectsMissingToken() throws Exception {
        forbidden();
    }

    @Test
    void rejectsDuplicateSealTokens() throws Exception {
        forbidden(SEAL, SEAL);
    }

    @Test
    void rejectsLegacyReservationToken() throws Exception {
        forbidden(LEGACY);
    }

    private void conflict(Source source) throws Exception {
        when(orders.source("O1", SOURCE)).thenReturn(Result.ok(source));
        seal(SEAL).andExpect(status().isConflict());
        verify(orders, times(1)).source("O1", SOURCE);
        verifyNoMoreInteractions(orders);
        verifyNoInteractions(ledger, payments, legacy, benefits, compensation, db);
    }

    @Test
    void rejectsReadyOrder() throws Exception {
        conflict(source(Phase.LEGACY_READY, "g1", 10));
    }

    @Test
    void rejectsDifferentGeneration() throws Exception {
        conflict(source(Phase.FAILED, "g2", 10));
    }

    @Test
    void rejectsChangedPointsDespiteMatchingStoredHash() throws Exception {
        var changed = source(Phase.FAILED, "g1", 11);
        assertTrue(changed.matchesLegacy(command, Phase.FAILED));
        conflict(changed);
    }
}

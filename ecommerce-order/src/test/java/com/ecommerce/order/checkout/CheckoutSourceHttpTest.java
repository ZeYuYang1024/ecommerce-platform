package com.ecommerce.order.checkout;

import com.ecommerce.common.config.JacksonConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class CheckoutSourceHttpTest {
    private static final String PAYMENT = "test-payment-source-0123456789abcdef";
    private static final String OUTCOME = "test-member-outcome-0123456789abcdef";
    private static final String QUERY = RoutedCheckout.READ + " where r.order_no=?";

    private final JdbcTemplate reads = mock(JdbcTemplate.class);
    private final AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
    private CheckoutInternal controller;
    private JsonMapper mapper;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        var env = new MockEnvironment()
                .withProperty("spring.datasource.url", "jdbc:fake:checkout")
                .withProperty("spring.datasource.username", "test")
                .withProperty("spring.datasource.password", "test")
                .withProperty("checkout.v2.tokens.payment-order-source", PAYMENT)
                .withProperty("checkout.v2.tokens.member-order-outcome", OUTCOME);
        context.setEnvironment(env);
        context.register(JacksonConfig.class);
        context.refresh();
        mapper = context.getBean(JsonMapper.class);
        controller = new CheckoutInternal(env, mock(CheckoutDriver.class));
        ReflectionTestUtils.setField(controller, "reads", reads);
        assertSame(reads, ReflectionTestUtils.getField(controller, "reads"));
        mvc = MockMvcBuilders.standaloneSetup(controller)
                .setMessageConverters(new JacksonJsonHttpMessageConverter(mapper)).build();
    }

    @AfterEach
    void tearDown() {
        try {
            if (controller != null) controller.close();
        } finally {
            context.close();
        }
    }

    @Test
    void returnsCommittedV2SourceWithLargeStringIds() throws Exception {
        Map<String, Object> row = Map.ofEntries(
                Map.entry("order_no", "C1001"),
                Map.entry("user_id", 9007199254740993L),
                Map.entry("origin", "V2"),
                Map.entry("phase", "ACCEPTED"),
                Map.entry("intent_id", "intent-1"),
                Map.entry("decision", "COMMIT"),
                Map.entry("version", 9007199254740995L),
                Map.entry("points_hash", "a".repeat(64)),
                Map.entry("coupon_hash", "b".repeat(64)),
                Map.entry("user_coupon_id", 9007199254740997L),
                Map.entry("points", 300));
        when(reads.queryForList(QUERY, "C1001")).thenReturn(List.of(row));

        var body = source(PAYMENT).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        verifySourceQuery();
        assertEquals(mapper.readTree("""
                {"code":200,"message":"success","data":{
                  "orderNo":"C1001","userId":"9007199254740993","origin":"V2","phase":"ACCEPTED",
                  "generation":null,"intentId":"intent-1","decision":"COMMIT","decisionVersion":"9007199254740995",
                  "assetHashes":{
                    "POINTS":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
                    "COUPON":"bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"
                  },"userCouponId":"9007199254740997","points":300}}
                """), mapper.readTree(body));
    }

    @Test
    void missingTokenIsForbidden() throws Exception {
        assertForbidden();
    }

    @Test
    void memberOutcomeTokenIsForbidden() throws Exception {
        assertForbidden(OUTCOME);
    }

    @Test
    void duplicatePaymentTokensAreForbidden() throws Exception {
        assertForbidden(PAYMENT, PAYMENT);
    }

    @Test
    void missingSourceReturnsEmptyNotFound() throws Exception {
        when(reads.queryForList(QUERY, "C1001")).thenReturn(List.of());
        source(PAYMENT).andExpect(status().isNotFound()).andExpect(content().bytes(new byte[0]));
        verifySourceQuery();
    }

    private void verifySourceQuery() {
        verify(reads).queryForList(QUERY, "C1001");
        verifyNoMoreInteractions(reads);
    }

    private void assertForbidden(String... tokens) throws Exception {
        source(tokens).andExpect(status().isForbidden()).andExpect(content().bytes(new byte[0]));
        verifyNoInteractions(reads);
    }

    private ResultActions source(String... tokens) throws Exception {
        var getSource = get("/internal/checkout/v2/sources/C1001");
        for (String token : tokens) getSource.header("X-Checkout-Token", token);
        var pending = mvc.perform(getSource).andExpect(request().asyncStarted()).andReturn();
        return mvc.perform(asyncDispatch(pending));
    }
}

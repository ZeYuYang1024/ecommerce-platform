package com.ecommerce.payment.controller;

import com.ecommerce.common.checkout.CheckoutV2.RefundPage;
import com.ecommerce.payment.service.RefundLedger;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.util.List;
import java.util.stream.Stream;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup;

class CheckoutRefundTokenConfigurationTest {
    private static final String PATH = "/internal/checkout/v2/refunds";
    private static final String HEADER = "X-Checkout-Token";
    private static final String ORDER = "o".repeat(32);
    private static final String MEMBER = "m".repeat(32);

    private final RefundLedger ledger = mock(RefundLedger.class);

    private MockMvc mvc(String orderToken, String memberToken) {
        return standaloneSetup(new CheckoutRefundController(ledger, orderToken, memberToken)).build();
    }

    private static Stream<Arguments> maxLengthTokenConfigurations() {
        String token = "x".repeat(256);
        return Stream.of(Arguments.of(token, MEMBER, token), Arguments.of(ORDER, token, token));
    }

    @ParameterizedTest
    @MethodSource("maxLengthTokenConfigurations")
    void acceptsMatchingMaxLengthToken(String order, String member, String token) throws Exception {
        assertDefaultPage(mvc(order, member), token);
    }

    private static Stream<Arguments> invalidTokenConfigurations() {
        return Stream.of("x".repeat(31), "x".repeat(257),
                        "x".repeat(16) + "," + "x".repeat(15),
                        "x".repeat(16) + " " + "x".repeat(15),
                        "x".repeat(16) + "é" + "x".repeat(15))
                .flatMap(invalid -> Stream.of(
                        Arguments.of(invalid, MEMBER, invalid, MEMBER),
                        Arguments.of(ORDER, invalid, invalid, ORDER)));
    }

    @ParameterizedTest
    @MethodSource("invalidTokenConfigurations")
    void rejectsMatchingInvalidTokenButAcceptsOtherCaller(String order, String member,
                                                         String invalid, String valid) throws Exception {
        MockMvc client = mvc(order, member);
        client.perform(get(PATH).header(HEADER, invalid)).andExpect(status().isForbidden());
        verifyNoInteractions(ledger);

        assertDefaultPage(client, valid);
    }

    private void assertDefaultPage(MockMvc client, String valid) throws Exception {
        when(ledger.page(null, 0L, 100)).thenReturn(new RefundPage(List.of(), "123"));
        assertPage(client.perform(get(PATH).header(HEADER, valid)), "123");
        verify(ledger).page(null, 0L, 100);
        verifyNoMoreInteractions(ledger);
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
}

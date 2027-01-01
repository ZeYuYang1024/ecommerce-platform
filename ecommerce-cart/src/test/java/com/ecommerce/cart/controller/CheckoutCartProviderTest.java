package com.ecommerce.cart.controller;

import com.ecommerce.cart.service.CartService;
import com.ecommerce.common.dto.CheckoutCartLine;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class CheckoutCartProviderTest {
    private final CartService service = mock(CartService.class);
    private final MockMvc mvc =
            MockMvcBuilders.standaloneSetup(new CheckoutCartController(service)).build();

    @ParameterizedTest
    @CsvSource({
            "17, 42",
            "9007199254740993, 9007199254740995",
            "9223372036854775807, 9007199254740995",
            "9007199254740993, 9223372036854775807"
    })
    void bindsPurchasedLinesInOrder(long userId, long orderId) throws Exception {
        var response = mvc.perform(cleanup(Long.toString(orderId)).header("X-User-Id", Long.toString(userId)))
                .andExpect(status().isOk())
                .andReturn().getResponse();
        assertSuccess(response.getContentAsByteArray());
        assertSuccess(new ClassPathResource("contracts/checkout-cart-success-v1.json").getContentAsByteArray());

        verify(service).removePurchased(userId, orderId, List.of(
                new CheckoutCartLine(9007199254740993L, 2, "line-a", 0L),
                new CheckoutCartLine(57L, 3, "line-b", 7L)));
        verifyNoMoreInteractions(service);
    }

    @Test
    void rejectsMissingUserHeaderBeforeCleanup() throws Exception {
        mvc.perform(cleanup()).andExpect(status().isBadRequest());
        verifyNoInteractions(service);
    }

    @ParameterizedTest
    @ValueSource(strings = {"abc", "9223372036854775808"})
    void rejectsInvalidUserHeaderBeforeCleanup(String userId) throws Exception {
        assertRejected(cleanup().header("X-User-Id", userId));
    }

    @ParameterizedTest
    @ValueSource(strings = {"abc", "9223372036854775808"})
    void rejectsInvalidOrderIdBeforeCleanup(String orderId) throws Exception {
        assertRejected(cleanup(orderId).header("X-User-Id", "17"));
    }

    @Test
    void rejectsEmptyBodyBeforeCleanup() throws Exception {
        assertRejectedBody("");
    }

    @Test
    void rejectsTruncatedJsonBeforeCleanup() throws Exception {
        String lines = purchasedLines().stripTrailing();
        assertRejectedBody(lines.substring(0, lines.length() - 1));
    }

    @Test
    void rejectsSingleObjectBeforeCleanup() throws Exception {
        var lines = new JsonMapper().readTree(purchasedLines());
        assertRejectedBody(lines.get(0).toString());
    }

    @Test
    void rejectsInvalidSecondSkuIdWithoutCleaningFirstLine() throws Exception {
        var lines = new JsonMapper().readTree(purchasedLines());
        lines.get(1).asObject().put("skuId", "abc");
        assertRejectedBody(lines.toString());
    }

    private void assertRejectedBody(String body) throws Exception {
        assertRejected(cleanup().header("X-User-Id", "17").content(body));
    }

    private void assertRejected(MockHttpServletRequestBuilder request) throws Exception {
        mvc.perform(request).andExpect(status().isBadRequest());
        verifyNoInteractions(service);
    }

    private static void assertSuccess(byte[] json) {
        var body = new JsonMapper().readTree(json);
        var code = body.path("code");
        assertThat(code.isIntegralNumber()).isTrue();
        assertThat(code.bigIntegerValue()).isEqualTo(200);
        assertThat(body.path("message").stringValue()).isEqualTo("success");
        assertThat(body.hasNonNull("data")).isFalse();
    }

    private MockHttpServletRequestBuilder cleanup() throws IOException {
        return cleanup("42");
    }

    private MockHttpServletRequestBuilder cleanup(String orderId) throws IOException {
        return post("/internal/cart/orders/{orderId}", orderId).contentType(MediaType.APPLICATION_JSON)
                .content(purchasedLines());
    }

    private String purchasedLines() throws IOException {
        return new ClassPathResource("contracts/checkout-cart-lines-v1.json")
                .getContentAsString(StandardCharsets.UTF_8);
    }
}

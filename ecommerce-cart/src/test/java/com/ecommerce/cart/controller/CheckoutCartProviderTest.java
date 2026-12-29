package com.ecommerce.cart.controller;

import com.ecommerce.cart.service.CartService;
import com.ecommerce.common.dto.CheckoutCartLine;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class CheckoutCartProviderTest {
    private final CartService service = mock(CartService.class);
    private final MockMvc mvc =
            MockMvcBuilders.standaloneSetup(new CheckoutCartController(service)).build();

    @Test
    void bindsPurchasedLinesInOrder() throws Exception {
        var response = mvc.perform(cleanup().header("X-User-Id", "17"))
                .andExpect(status().isOk())
                .andReturn().getResponse();
        assertSuccess(response.getContentAsByteArray());
        assertSuccess(new ClassPathResource("contracts/checkout-cart-success-v1.json").getContentAsByteArray());

        verify(service).removePurchased(17L, 42L, List.of(
                new CheckoutCartLine(9007199254740993L, 2, "line-a", 0L),
                new CheckoutCartLine(57L, 3, "line-b", 7L)));
        verifyNoMoreInteractions(service);
    }

    @Test
    void rejectsMissingUserHeaderBeforeCleanup() throws Exception {
        mvc.perform(cleanup()).andExpect(status().isBadRequest());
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
        return post("/internal/cart/orders/42").contentType(MediaType.APPLICATION_JSON)
                .content(new ClassPathResource("contracts/checkout-cart-lines-v1.json").getContentAsByteArray());
    }
}

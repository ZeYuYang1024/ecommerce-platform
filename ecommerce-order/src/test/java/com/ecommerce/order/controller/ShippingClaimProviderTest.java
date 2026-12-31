package com.ecommerce.order.controller;

import com.ecommerce.order.aftersale.OrderAfterSales;
import com.ecommerce.order.fulfillment.OrderFulfillment;
import com.ecommerce.order.lifecycle.OrderLifecycle;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.only;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class ShippingClaimProviderTest {
    private final OrderFulfillment.Claims claims = mock(OrderFulfillment.Claims.class);
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new AfterSaleController(
            mock(OrderAfterSales.class), mock(OrderAfterSales.Manual.class), mock(OrderLifecycle.class), claims))
            .build();

    private static String path(long orderId) {
        return "/api/v1/internal/orders/" + orderId + "/shipping-claim";
    }

    @ParameterizedTest
    @CsvSource({
            "42, 93",
            "9007199254740993, 9007199254740995",
            "9223372036854775807, 9007199254740993"
    })
    void claimManagedShipping(long orderId, long shippingId) throws Exception {
        perform(put(path(orderId)).queryParam("shippingId", Long.toString(shippingId)).queryParam("managed", "true"));
        verify(claims, only()).claim(orderId, "SN-17", shippingId, true);
    }

    @Test
    void legacyClaimDefaultsToUnmanagedWithoutShippingId() throws Exception {
        perform(put(path(42L)));
        verify(claims, only()).claim(42L, "SN-17", null, false);
    }

    @ParameterizedTest
    @ValueSource(longs = {42L, 9007199254740993L, Long.MAX_VALUE})
    void confirmShipping(long orderId) throws Exception {
        perform(put(path(orderId) + "/confirm"));
        verify(claims, only()).confirm(orderId, "SN-17");
    }

    @ParameterizedTest
    @ValueSource(longs = {42L, 9007199254740993L, Long.MAX_VALUE})
    void releaseUnconfirmedShipping(long orderId) throws Exception {
        perform(delete(path(orderId)));
        verify(claims, only()).releaseUnconfirmed(orderId, "SN-17");
    }

    @ParameterizedTest
    @ValueSource(longs = {42L, 9007199254740993L, Long.MAX_VALUE})
    void releaseCancelledShipping(long orderId) throws Exception {
        perform(delete(path(orderId) + "/cancelled"));
        verify(claims, only()).releaseCancelled(orderId, "SN-17");
    }

    private void perform(MockHttpServletRequestBuilder request) throws Exception {
        mvc.perform(request.queryParam("shippingNo", "SN-17"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));
    }
}

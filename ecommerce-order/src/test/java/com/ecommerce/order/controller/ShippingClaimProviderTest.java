package com.ecommerce.order.controller;

import com.ecommerce.order.aftersale.OrderAfterSales;
import com.ecommerce.order.fulfillment.OrderFulfillment;
import com.ecommerce.order.lifecycle.OrderLifecycle;
import org.junit.jupiter.api.Test;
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
    private static final String BASE = "/api/v1/internal/orders/42/shipping-claim";
    private final OrderFulfillment.Claims claims = mock(OrderFulfillment.Claims.class);
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new AfterSaleController(
            mock(OrderAfterSales.class), mock(OrderAfterSales.Manual.class), mock(OrderLifecycle.class), claims))
            .build();

    @Test
    void claimManagedShipping() throws Exception {
        perform(put(BASE).queryParam("shippingId", "93").queryParam("managed", "true"));
        verify(claims, only()).claim(42L, "SN-17", 93L, true);
    }

    @Test
    void legacyClaimDefaultsToUnmanagedWithoutShippingId() throws Exception {
        perform(put(BASE));
        verify(claims, only()).claim(42L, "SN-17", null, false);
    }

    @Test
    void confirmShipping() throws Exception {
        perform(put(BASE + "/confirm"));
        verify(claims, only()).confirm(42L, "SN-17");
    }

    @Test
    void releaseUnconfirmedShipping() throws Exception {
        perform(delete(BASE));
        verify(claims, only()).releaseUnconfirmed(42L, "SN-17");
    }

    @Test
    void releaseCancelledShipping() throws Exception {
        perform(delete(BASE + "/cancelled"));
        verify(claims, only()).releaseCancelled(42L, "SN-17");
    }

    private void perform(MockHttpServletRequestBuilder request) throws Exception {
        mvc.perform(request.queryParam("shippingNo", "SN-17"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));
    }
}

package com.ecommerce.coupon.controller;

import com.ecommerce.coupon.checkout.CheckoutAuth;
import com.ecommerce.coupon.checkout.LegacyCoupons;
import com.ecommerce.coupon.service.CouponService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.math.BigDecimal;
import java.util.Map;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class CouponVerifyProviderTest {
    private final CouponService service = mock(CouponService.class);
    private final CheckoutAuth auth = mock(CheckoutAuth.class);
    @SuppressWarnings("unchecked")
    private final ObjectProvider<LegacyCoupons> guarded = mock(ObjectProvider.class);
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(
            new InternalCouponController(service, guarded, auth)).build();

    @Test
    void bindsMerchantIdsAndExactSubtotals() throws Exception {
        var sample = new ClassPathResource("contracts/coupon-verify-v1.json");
        mvc.perform(post("/api/v1/internal/coupons/verify")
                        .contentType(MediaType.APPLICATION_JSON).content(sample.getContentAsByteArray()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));

        verify(service).verify(9007199254740993L, 9007199254740995L, new BigDecimal("123.57"),
                Map.of(101L, new BigDecimal("100.12"), 202L, new BigDecimal("23.45")));
        verifyNoMoreInteractions(service);
        verifyNoInteractions(guarded, auth);
    }
}

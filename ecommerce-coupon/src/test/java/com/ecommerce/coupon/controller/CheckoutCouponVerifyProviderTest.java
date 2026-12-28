package com.ecommerce.coupon.controller;

import com.ecommerce.coupon.checkout.CheckoutAuth;
import com.ecommerce.coupon.checkout.LegacyCoupons;
import com.ecommerce.coupon.service.CouponService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.math.BigDecimal;
import java.util.Map;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class CheckoutCouponVerifyProviderTest {
    @Test
    void bindsCouponAndUserIdsWithMerchantSubtotals() throws Exception {
        var service = mock(CouponService.class);
        var controller = new InternalCouponController(service,
                new DefaultListableBeanFactory().getBeanProvider(LegacyCoupons.class),
                mock(CheckoutAuth.class));
        var sample = new ClassPathResource("contracts/checkout-coupon-verify-v1.json");
        MockMvcBuilders.standaloneSetup(controller).build()
                .perform(post("/api/v1/internal/coupons/verify").contentType(MediaType.APPLICATION_JSON)
                        .content(sample.getContentAsByteArray()))
                .andExpect(status().isOk());

        verify(service).verify(9007199254740993L, 17L, new BigDecimal("85.73"),
                Map.of(31L, new BigDecimal("65.12"), 42L, new BigDecimal("20.61")));
        verifyNoMoreInteractions(service);
    }
}

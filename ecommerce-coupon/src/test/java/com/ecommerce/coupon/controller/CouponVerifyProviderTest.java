package com.ecommerce.coupon.controller;

import com.ecommerce.common.config.JacksonConfig;
import com.ecommerce.common.dto.CouponVerifyVO;
import com.ecommerce.coupon.checkout.CheckoutAuth;
import com.ecommerce.coupon.checkout.LegacyCoupons;
import com.ecommerce.coupon.service.CouponService;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.util.Map;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class CouponVerifyProviderTest {
    @Test
    void bindsVerificationWithMerchantSubtotals() throws Exception {
        try (var context = new AnnotationConfigApplicationContext(JacksonConfig.class)) {
            var service = mock(CouponService.class);
            var controller = new InternalCouponController(service,
                    context.getBeanProvider(LegacyCoupons.class), mock(CheckoutAuth.class));
            var mvc = MockMvcBuilders.standaloneSetup(controller)
                    .setMessageConverters(new JacksonJsonHttpMessageConverter(context.getBean(JsonMapper.class)))
                    .build();
            var amount = new BigDecimal("109.68");
            var subtotals = Map.of(17L, new BigDecimal("75.23"), 29L, new BigDecimal("34.45"));
            var result = new CouponVerifyVO();
            result.setValid(true);
            when(service.verify(9007199254740993L, 42L, amount, subtotals)).thenReturn(result);

            var response = mvc.perform(post("/api/v1/internal/coupons/verify")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(new ClassPathResource("contracts/coupon-verify-v1.json").getContentAsByteArray()))
                    .andExpect(status().isOk());

            verify(service).verify(9007199254740993L, 42L, amount, subtotals);
            response.andExpect(jsonPath("$.code").value(200))
                    .andExpect(jsonPath("$.data.valid").value(true));
        }
    }
}

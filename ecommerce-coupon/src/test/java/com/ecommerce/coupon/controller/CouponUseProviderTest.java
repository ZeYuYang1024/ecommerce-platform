package com.ecommerce.coupon.controller;

import com.ecommerce.common.config.JacksonConfig;
import com.ecommerce.common.exception.GlobalExceptionHandler;
import com.ecommerce.common.result.BusinessException;
import com.ecommerce.coupon.checkout.CheckoutAuth;
import com.ecommerce.coupon.checkout.LegacyCoupons;
import com.ecommerce.coupon.common.CouponErrorCode;
import com.ecommerce.coupon.service.CouponService;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class CouponUseProviderTest {
    private final CouponService service = mock(CouponService.class);
    private final LegacyCoupons legacy = mock(LegacyCoupons.class);
    private final CheckoutAuth auth = mock(CheckoutAuth.class);
    @SuppressWarnings("unchecked")
    private final ObjectProvider<LegacyCoupons> guarded = mock(ObjectProvider.class);
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(
            new InternalCouponController(service, guarded, auth)).build();

    @Test
    void usesCouponWithoutReadingGeneration() throws Exception {
        postUse();

        verify(service).use(9007199254740993L, "ORD-42");
        verifyNoMoreInteractions(service);
        verifyNoInteractions(auth, legacy);
    }

    @Test
    void forwardsGenerationOnlyToGuardedService() throws Exception {
        when(guarded.getIfAvailable()).thenReturn(legacy);
        when(auth.generation(any(HttpServletRequest.class))).thenReturn("gen-17");

        var request = postUse();

        verify(auth).generation(same(request));
        verify(legacy).use("ORD-42", 9007199254740993L, "gen-17");
        verifyNoMoreInteractions(auth, legacy);
        verifyNoInteractions(service);
    }

    @Test
    void returnsCouponAlreadyUsedFailure() throws Exception {
        doThrow(new BusinessException(CouponErrorCode.COUPON_ALREADY_USED))
                .when(service).use(9007199254740993L, "ORD-42");

        var request = new ClassPathResource("contracts/coupon-use-v1.json");
        var sample = new ClassPathResource("contracts/coupon-use-already-used-v1.json");
        try (var context = new AnnotationConfigApplicationContext(JacksonConfig.class)) {
            var mapper = context.getBean(JsonMapper.class);
            var response = MockMvcBuilders.standaloneSetup(new InternalCouponController(service, guarded, auth))
                    .setControllerAdvice(new GlobalExceptionHandler())
                    .setMessageConverters(new JacksonJsonHttpMessageConverter(mapper))
                    .build()
                    .perform(post("/api/v1/internal/coupons/use")
                            .contentType(MediaType.APPLICATION_JSON).content(request.getContentAsByteArray()))
                    .andExpect(status().isOk())
                    .andReturn().getResponse();
            assertThat(mapper.readTree(response.getContentAsByteArray()))
                    .isEqualTo(mapper.readTree(sample.getContentAsByteArray()));
        }

        verify(service).use(9007199254740993L, "ORD-42");
        verifyNoMoreInteractions(service);
        verifyNoInteractions(auth, legacy);
    }

    private HttpServletRequest postUse() throws Exception {
        var sample = new ClassPathResource("contracts/coupon-use-v1.json");
        return mvc.perform(post("/api/v1/internal/coupons/use")
                        .contentType(MediaType.APPLICATION_JSON).content(sample.getContentAsByteArray()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andReturn().getRequest();
    }
}

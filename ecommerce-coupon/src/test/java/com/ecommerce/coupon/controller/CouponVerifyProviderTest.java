package com.ecommerce.coupon.controller;

import com.ecommerce.common.config.JacksonConfig;
import com.ecommerce.common.dto.CouponVerifyVO;
import com.ecommerce.common.exception.GlobalExceptionHandler;
import com.ecommerce.common.result.BusinessException;
import com.ecommerce.coupon.checkout.CheckoutAuth;
import com.ecommerce.coupon.common.CouponErrorCode;
import com.ecommerce.coupon.checkout.LegacyCoupons;
import com.ecommerce.coupon.service.CouponService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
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

    @Test
    void returnsSuccessfulVerificationWithStringTemplateId() throws Exception {
        var coupon = new CouponVerifyVO();
        coupon.setValid(true);
        coupon.setDiscount(new BigDecimal("12.34"));
        coupon.setCouponName("满百优惠券");
        coupon.setTemplateId(9007199254740997L);
        when(service.verify(anyLong(), anyLong(), any(BigDecimal.class), anyMap())).thenReturn(coupon);

        assertVerificationResponse("coupon-verify-success-v1.json");
    }

    @Test
    void returnsMerchantNotInOrderFailure() throws Exception {
        when(service.verify(anyLong(), anyLong(), any(BigDecimal.class), anyMap()))
                .thenThrow(new BusinessException(CouponErrorCode.COUPON_MERCHANT_NOT_IN_ORDER));

        assertVerificationResponse("coupon-verify-merchant-not-in-order-v1.json");
    }

    private void assertVerificationResponse(String filename) throws Exception {
        var request = new ClassPathResource("contracts/coupon-verify-v1.json");
        var sample = new ClassPathResource("contracts/" + filename);
        try (var context = new AnnotationConfigApplicationContext(JacksonConfig.class)) {
            var mapper = context.getBean(JsonMapper.class);
            var response = MockMvcBuilders.standaloneSetup(new InternalCouponController(service, guarded, auth))
                    .setControllerAdvice(new GlobalExceptionHandler())
                    .setMessageConverters(new JacksonJsonHttpMessageConverter(mapper))
                    .build()
                    .perform(post("/api/v1/internal/coupons/verify")
                            .contentType(MediaType.APPLICATION_JSON).content(request.getContentAsByteArray()))
                    .andExpect(status().isOk())
                    .andReturn().getResponse();
            var reader = mapper.reader().with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);
            var actual = reader.readTree(response.getContentAsByteArray());
            var expected = reader.readTree(sample.getContentAsByteArray());
            assertThat(actual).isEqualTo(expected);
        }
    }
}

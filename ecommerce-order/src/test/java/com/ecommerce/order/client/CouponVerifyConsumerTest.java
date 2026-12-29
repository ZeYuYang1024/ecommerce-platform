package com.ecommerce.order.client;

import com.ecommerce.common.config.JacksonConfig;
import com.ecommerce.common.dto.CouponVerifyVO;
import com.ecommerce.order.client.dto.CouponVerifyRequest;
import com.ecommerce.common.result.Result;
import feign.Feign;
import feign.Request;
import feign.Response;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.openfeign.support.FeignHttpMessageConverters;
import org.springframework.cloud.openfeign.support.HttpMessageConverterCustomizer;
import org.springframework.cloud.openfeign.support.SpringEncoder;
import org.springframework.cloud.openfeign.support.SpringMvcContract;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class CouponVerifyConsumerTest {
    @Test
    void sendsStringIdsAndNumericMerchantSubtotals() throws IOException {
        var sample = Path.of("../ecommerce-coupon/src/test/resources/contracts/coupon-verify-v1.json");
        var successBody = Files.readAllBytes(sample.resolveSibling("coupon-verify-success-v1.json"));
        try (var context = couponContext()) {
            var mapper = context.getBean(JsonMapper.class);
            var requests = new ArrayList<Request>();
            var result = verifyCoupon(context, successBody, requests);

            assertSuccessfulVerification(result);
            assertThat(requests).hasSize(1);
            var request = requests.getFirst();
            assertThat(request.httpMethod()).isEqualTo(Request.HttpMethod.POST);
            assertThat(request.url()).isEqualTo("http://ecommerce-coupon/api/v1/internal/coupons/verify");
            assertThat(request.headers().get(HttpHeaders.CONTENT_TYPE)).singleElement().satisfies(value ->
                    assertThat(MediaType.APPLICATION_JSON.includes(MediaType.parseMediaType(value))).isTrue());
            var reader = mapper.reader().with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);
            var actual = reader.readTree(request.body());
            var expected = reader.readTree(Files.readAllBytes(sample));
            assertThat(actual).isEqualTo(expected);
        }
    }

    @Test
    void decodesMerchantNotInOrderFailure() throws IOException {
        var sample = Path.of("../ecommerce-coupon/src/test/resources/contracts/coupon-verify-merchant-not-in-order-v1.json");
        try (var context = couponContext()) {
            var mapper = context.getBean(JsonMapper.class);
            var bytes = Files.readAllBytes(sample);
            assertThat(mapper.readTree(bytes).has("data")).as("/data").isFalse();

            var result = verifyCoupon(context, bytes, new ArrayList<>());
            assertThat(result.getCode()).isEqualTo(70010011);
            assertThat(result.getMessage()).isEqualTo("订单没有该店铺的商品");
            assertThat(result.getData()).isNull();
        }
    }

    private static AnnotationConfigApplicationContext couponContext() {
        var context = new AnnotationConfigApplicationContext();
        context.register(JacksonConfig.class, FeignHttpMessageConverters.class);
        context.registerBean(HttpMessageConverterCustomizer.class, () -> converters ->
                converters.addFirst(new JacksonJsonHttpMessageConverter(context.getBean(JsonMapper.class))));
        context.refresh();
        return context;
    }

    private static Result<CouponVerifyVO> verifyCoupon(AnnotationConfigApplicationContext context, byte[] responseBody,
                                                       List<Request> requests) {
        var mapper = context.getBean(JsonMapper.class);
        var client = Feign.builder()
                .contract(new SpringMvcContract())
                .encoder(new SpringEncoder(context.getBeanProvider(FeignHttpMessageConverters.class)))
                .client((request, options) -> {
                    requests.add(request);
                    return Response.builder().request(request).status(200).reason("OK")
                            .body(responseBody).build();
                })
                .decoder((response, type) -> mapper.readValue(
                        response.body().asInputStream(), mapper.getTypeFactory().constructType(type)))
                .target(CouponClient.class, "http://ecommerce-coupon");

        return client.verify(new CouponVerifyRequest(
                9007199254740993L, 9007199254740995L, new BigDecimal("123.57"),
                Map.of(101L, new BigDecimal("100.12"), 202L, new BigDecimal("23.45"))));
    }

    @Test
    void decodesSuccessfulVerificationUsingClientReturnType() throws Exception {
        var sample = Path.of("../ecommerce-coupon/src/test/resources/contracts/coupon-verify-success-v1.json");
        var method = CouponClient.class.getMethod("verify", CouponVerifyRequest.class);
        try (var context = new AnnotationConfigApplicationContext(JacksonConfig.class)) {
            var mapper = context.getBean(JsonMapper.class);
            var bytes = Files.readAllBytes(sample);
            var response = mapper.readTree(bytes);
            assertThat(response.at("/code").isIntegralNumber()).as("/code").isTrue();
            assertThat(response.at("/data/valid").isBoolean()).as("/data/valid").isTrue();
            assertThat(response.at("/data/discount").isNumber()).as("/data/discount").isTrue();
            assertThat(response.at("/data/templateId").isString()).as("/data/templateId").isTrue();

            var type = mapper.getTypeFactory().constructType(method.getGenericReturnType());
            Result<?> result = mapper.readValue(bytes, type);
            assertSuccessfulVerification(result);
        }
    }

    private static void assertSuccessfulVerification(Result<?> result) {
        assertThat(result.getCode()).isEqualTo(200);
        assertThat(result.getMessage()).isEqualTo("success");
        assertThat(result.getData()).isInstanceOfSatisfying(CouponVerifyVO.class, coupon -> {
            assertThat(coupon.isValid()).isTrue();
            assertThat(coupon.getDiscount()).isEqualByComparingTo(new BigDecimal("12.34"));
            assertThat(coupon.getCouponName()).isEqualTo("满百优惠券");
            assertThat(coupon.getTemplateId()).isEqualTo(9007199254740997L);
        });
    }
}

package com.ecommerce.order.client;

import com.ecommerce.order.client.dto.CouponUseRequest;
import com.ecommerce.common.result.Result;
import feign.Feign;
import feign.Request;
import feign.Response;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.openfeign.support.SpringMvcContract;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;

import static org.assertj.core.api.Assertions.assertThat;

class CouponUseConsumerTest {
    @Test
    void sendsCouponIdAsStringWithOrderNumber() throws IOException {
        var sample = Path.of("../ecommerce-coupon/src/test/resources/contracts/coupon-use-v1.json");
        try (var context = JsonClientTestSupport.clientContext()) {
            var mapper = context.getBean(JsonMapper.class);
            var requests = new ArrayList<Request>();
            var client = Feign.builder()
                    .contract(new SpringMvcContract())
                    .encoder(JsonClientTestSupport.encoder(context))
                    .client((request, options) -> {
                        requests.add(request);
                        return Response.builder().request(request).status(200).reason("OK").build();
                    })
                    .decoder((response, type) -> Result.ok())
                    .target(CouponClient.class, "http://ecommerce-coupon");

            client.use(new CouponUseRequest(9007199254740993L, "ORD-42"));

            assertThat(requests).hasSize(1);
            var request = requests.getFirst();
            assertThat(request.httpMethod()).isEqualTo(Request.HttpMethod.POST);
            assertThat(request.url()).isEqualTo("http://ecommerce-coupon/api/v1/internal/coupons/use");
            JsonClientTestSupport.assertJsonContentType(request.headers());
            assertThat(mapper.readTree(request.body())).isEqualTo(mapper.readTree(Files.readAllBytes(sample)));
        }
    }

    @Test
    void decodesCouponAlreadyUsedFailure() throws IOException {
        var sample = Path.of("../ecommerce-coupon/src/test/resources/contracts/coupon-use-already-used-v1.json");
        var bytes = Files.readAllBytes(sample);
        try (var context = JsonClientTestSupport.clientContext()) {
            var mapper = context.getBean(JsonMapper.class);
            assertThat(mapper.readTree(bytes).has("data")).as("/data").isFalse();

            var client = Feign.builder()
                    .contract(new SpringMvcContract())
                    .encoder(JsonClientTestSupport.encoder(context))
                    .client((request, options) -> Response.builder().request(request).status(200).reason("OK")
                            .body(bytes).build())
                    .decoder((response, type) -> mapper.readValue(
                            response.body().asInputStream(), mapper.getTypeFactory().constructType(type)))
                    .target(CouponClient.class, "http://ecommerce-coupon");

            var result = client.use(new CouponUseRequest(9007199254740993L, "ORD-42"));
            assertThat(result.getCode()).isEqualTo(70010006);
            assertThat(result.getMessage()).isEqualTo("优惠券已使用");
            assertThat(result.getData()).isNull();
        }
    }
}

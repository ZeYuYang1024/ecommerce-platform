package com.ecommerce.order.client;

import com.ecommerce.common.config.JacksonConfig;
import com.ecommerce.common.result.Result;
import com.ecommerce.order.client.dto.ShippingOrderLookupVO;
import feign.Feign;
import feign.Request;
import feign.Response;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.openfeign.support.SpringMvcContract;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;

import static org.assertj.core.api.Assertions.assertThat;

class ShippingByOrderConsumerTest {

    @Test
    void decodesShippingIdFromProviderSample() throws Exception {
        var sample = Path.of(System.getProperty("basedir", "."), "..", "ecommerce-logistics",
                "src/test/resources/contracts/shipping-by-order-v1.json");
        var result = lookup(Files.readAllBytes(sample));

        assertThat(result.getCode()).isEqualTo(200);
        assertThat(result.getMessage()).isEqualTo("success");
        assertThat(result.getData().getId()).isEqualTo(9007199254740995L);
    }

    @Test
    void decodesBusinessNotFoundWithHttpOk() {
        var result = lookup("""
                {"code":404,"message":"shipping not found","data":null}
                """.getBytes(StandardCharsets.UTF_8));

        assertThat(result.getCode()).isEqualTo(404);
        assertThat(result.getMessage()).isEqualTo("shipping not found");
        assertThat(result.getData()).isNull();
    }

    private static Result<ShippingOrderLookupVO> lookup(byte[] json) {
        try (var context = new AnnotationConfigApplicationContext(JacksonConfig.class)) {
            var mapper = context.getBean(JsonMapper.class);
            var requests = new ArrayList<Request>();
            var client = Feign.builder()
                    .contract(new SpringMvcContract())
                    .client((request, options) -> {
                        requests.add(request);
                        return Response.builder().request(request).status(200).reason("OK").body(json).build();
                    })
                    .decoder((response, type) -> mapper.readValue(
                            response.body().asInputStream(), mapper.constructType(type)))
                    .target(LogisticsClient.class, "http://ecommerce-logistics");

            var result = client.getShippingByOrderId(9007199254740993L);

            assertThat(requests).hasSize(1);
            var request = requests.getFirst();
            assertThat(request.httpMethod()).isEqualTo(Request.HttpMethod.GET);
            assertThat(request.url()).isEqualTo(
                    "http://ecommerce-logistics/api/v1/internal/logistics/shipping/by-order/9007199254740993");
            assertThat(request.body()).isNull();
            return result;
        }
    }
}

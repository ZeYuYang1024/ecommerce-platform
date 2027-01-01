package com.ecommerce.payment.client;

import com.ecommerce.common.config.JacksonConfig;
import com.ecommerce.common.result.Result;
import feign.Feign;
import feign.Response;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.cloud.openfeign.support.FeignHttpMessageConverters;
import org.springframework.cloud.openfeign.support.SpringDecoder;
import org.springframework.cloud.openfeign.support.SpringMvcContract;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class MerchantOrderNosConsumerTest {
    private static Stream<Arguments> cases() {
        var orders = List.of("000123", "9007199254740995");
        return Stream.of(
                Arguments.of("aboveSafeInteger", 9007199254740993L, "populated", orders),
                Arguments.of("aboveSafeInteger", 9007199254740993L, "empty", List.of()),
                Arguments.of("maxLong", Long.MAX_VALUE, "populated", orders),
                Arguments.of("maxLong", Long.MAX_VALUE, "empty", List.of()));
    }

    @ParameterizedTest
    @MethodSource("cases")
    void merchantOrderNosV1(String key, long merchantId, String state, List<String> expected) throws Exception {
        try (var context = new AnnotationConfigApplicationContext(JacksonConfig.class, FeignHttpMessageConverters.class)) {
            var mapper = context.getBean(JsonMapper.class);
            var sample = Path.of("../ecommerce-order/src/test/resources/contracts/merchant-order-nos-v1.json");
            var contract = mapper.readTree(Files.readAllBytes(sample));
            var path = contract.required("path").stringValue();
            var query = contract.required("queries").required(key).stringValue();
            assertThat(contract.required("method").stringValue()).isEqualTo("GET");
            assertThat(path).isEqualTo("/api/v1/internal/orders/merchant/order-nos");
            assertThat(query).isEqualTo("merchantId=" + merchantId);

            var body = contract.required(state);
            assertThat(body.required("code")).isEqualTo(mapper.getNodeFactory().numberNode(200));
            assertThat(body.required("message").stringValue()).isEqualTo("success");
            assertThat(body.required("data")).isEqualTo(mapper.valueToTree(expected));

            var client = Feign.builder().contract(new SpringMvcContract())
                    .decoder(new SpringDecoder(context.getBeanProvider(FeignHttpMessageConverters.class)))
                    .client((request, options) -> {
                        var uri = URI.create(request.url());
                        assertThat(request.httpMethod().name()).isEqualTo("GET");
                        assertThat(uri.getRawPath()).isEqualTo(path);
                        assertThat(uri.getRawQuery()).isEqualTo(query);
                        return Response.builder().request(request).status(200)
                                .headers(Map.of("Content-Type", List.of("application/json")))
                                .body(mapper.writeValueAsBytes(body)).build();
                    }).target(OrderClient.class, "http://order");

            Result<List<String>> result = client.listOrderNosByMerchant(merchantId);
            assertThat(result.getCode()).isEqualTo(200);
            assertThat(result.getMessage()).isEqualTo("success");
            assertThat(result.getData()).containsExactlyElementsOf(expected);
        }
    }
}

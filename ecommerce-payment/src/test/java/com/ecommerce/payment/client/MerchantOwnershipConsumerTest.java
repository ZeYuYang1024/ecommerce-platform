package com.ecommerce.payment.client;

import com.ecommerce.common.config.JacksonConfig;
import com.ecommerce.common.result.Result;
import feign.Feign;
import feign.Response;
import org.springframework.cloud.openfeign.support.FeignHttpMessageConverters;
import org.springframework.cloud.openfeign.support.SpringDecoder;
import org.springframework.cloud.openfeign.support.SpringMvcContract;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class MerchantOwnershipConsumerTest {
    @ParameterizedTest
    @CsvSource({
            "owned,true,2001,2001",
            "denied,false,2001,2001",
            "owned,true,9007199254740993,9007199254740993",
            "denied,false,9007199254740993,9007199254740993",
            "owned,true,9223372036854775807,9223372036854775807",
            "denied,false,9223372036854775807,9223372036854775807"
    })
    void merchantOwnershipV1(String state, boolean expected, String merchantIdText, Long merchantId) throws Exception {
        try (var context = new AnnotationConfigApplicationContext(JacksonConfig.class, FeignHttpMessageConverters.class)) {
            var mapper = context.getBean(JsonMapper.class);
            var sample = Path.of("../ecommerce-order/src/test/resources/contracts/merchant-ownership-v1.json");
            var contract = mapper.readTree(Files.readAllBytes(sample));
            var body = contract.required(state);
            var data = body.required("data");
            assertThat(data.isBoolean()).isTrue();
            assertThat(data.booleanValue()).isEqualTo(expected);
            var query = contract.required("query");
            assertThat(query.required("merchantId").stringValue()).isEqualTo("2001");
            var client = Feign.builder().contract(new SpringMvcContract())
                    .decoder(new SpringDecoder(context.getBeanProvider(FeignHttpMessageConverters.class)))
                    .client((request, options) -> {
                        var uri = URI.create(request.url());
                        assertThat(request.httpMethod().name()).isEqualTo(contract.required("method").stringValue());
                        assertThat(uri.getRawPath()).isEqualTo(contract.required("path").stringValue());
                        var params = Arrays.stream(uri.getRawQuery().split("&", -1))
                                .map(pair -> pair.split("=", 2))
                                .map(parts -> Map.entry(URLDecoder.decode(parts[0], StandardCharsets.UTF_8),
                                        URLDecoder.decode(parts[1], StandardCharsets.UTF_8))).toList();
                        assertThat(params).containsExactlyInAnyOrder(
                                Map.entry("merchantId", merchantIdText),
                                Map.entry("orderNo", query.required("orderNo").stringValue()));
                        return Response.builder().request(request).status(200)
                                .headers(Map.of("Content-Type", List.of("application/json")))
                                .body(mapper.writeValueAsBytes(body)).build();
                    }).target(OrderClient.class, "http://order");

            Result<Boolean> result = client.merchantOwnsEntireOrder(merchantId, "ORDER-1");
            assertThat(result.getCode()).isEqualTo(200);
            assertThat(result.getMessage()).isEqualTo("success");
            assertThat(result.getData()).isInstanceOf(Boolean.class).isEqualTo(expected);
        }
    }
}

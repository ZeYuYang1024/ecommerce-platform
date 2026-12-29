package com.ecommerce.order.client;

import com.ecommerce.common.config.JacksonConfig;
import com.ecommerce.common.dto.CheckoutCartLine;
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
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class CheckoutCartConsumerTest {
    private static final Path CONTRACTS = Path.of("../ecommerce-cart/src/test/resources/contracts");

    @Test
    void sendsPurchasedLinesWithUserHeaderAndOrderPath() throws IOException {
        var sample = CONTRACTS.resolve("checkout-cart-lines-v1.json");
        try (var context = clientContext()) {
            var mapper = context.getBean(JsonMapper.class);
            var requests = new ArrayList<Request>();
            var client = client(context, requests, Files.readString(CONTRACTS.resolve("checkout-cart-success-v1.json")));

            Result<Void> result = client.removePurchased(17L, 42L, List.of(
                    new CheckoutCartLine(9007199254740993L, 2, "line-a", 0L),
                    new CheckoutCartLine(57L, 3, "line-b", 7L)));

            assertThat(result.getCode()).isEqualTo(200);
            assertThat(result.getMessage()).isEqualTo("success");
            assertThat(result.getData()).isNull();
            assertThat(requests).hasSize(1);
            var request = requests.getFirst();
            assertThat(request.httpMethod()).isEqualTo(Request.HttpMethod.POST);
            assertThat(request.url()).isEqualTo("http://ecommerce-cart/internal/cart/orders/42");
            assertThat(request.headers().get("X-User-Id")).containsExactly("17");
            var contentTypes = request.headers().entrySet().stream()
                    .filter(entry -> HttpHeaders.CONTENT_TYPE.equalsIgnoreCase(entry.getKey()))
                    .flatMap(entry -> entry.getValue().stream())
                    .toList();
            assertThat(contentTypes).as("Content-Type").singleElement().satisfies(value ->
                    assertThat(MediaType.APPLICATION_JSON.equalsTypeAndSubtype(MediaType.parseMediaType(value)))
                            .as("Expected application/json Content-Type, got %s", value).isTrue());
            assertThat(mapper.readTree(request.body())).isEqualTo(mapper.readTree(Files.readAllBytes(sample)));
        }
    }

    @Test
    void preservesSimulatedBusinessFailureOnHttp200() {
        try (var context = clientContext()) {
            var client = client(context, new ArrayList<>(), """
                    {"code":409,"message":"cleanup rejected"}
                    """);
            var result = client.removePurchased(17L, 42L, List.of());

            assertThat(result.getCode()).isEqualTo(409);
            assertThat(result.getMessage()).isEqualTo("cleanup rejected");
        }
    }

    private static AnnotationConfigApplicationContext clientContext() {
        var context = new AnnotationConfigApplicationContext();
        context.register(JacksonConfig.class, FeignHttpMessageConverters.class);
        context.registerBean(HttpMessageConverterCustomizer.class, () -> converters ->
                converters.addFirst(new JacksonJsonHttpMessageConverter(context.getBean(JsonMapper.class))));
        context.refresh();
        return context;
    }

    private static CartClient client(AnnotationConfigApplicationContext context, List<Request> requests, String json) {
        var mapper = context.getBean(JsonMapper.class);
        return Feign.builder()
                .contract(new SpringMvcContract())
                .encoder(new SpringEncoder(context.getBeanProvider(FeignHttpMessageConverters.class)))
                .client((request, options) -> {
                    requests.add(request);
                    return Response.builder().request(request).status(200).reason("OK")
                            .body(json, StandardCharsets.UTF_8).build();
                })
                .decoder((response, type) -> {
                    assertThat(type).isEqualTo(new ParameterizedTypeReference<Result<Void>>() {}.getType());
                    return mapper.readValue(response.body().asInputStream(), mapper.constructType(type));
                })
                .target(CartClient.class, "http://ecommerce-cart");
    }
}

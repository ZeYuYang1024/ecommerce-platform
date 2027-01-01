package com.ecommerce.payment.client;

import com.ecommerce.common.config.JacksonConfig;
import com.ecommerce.common.dto.ManualRefundCommand;
import com.ecommerce.common.result.Result;
import feign.Client;
import feign.Feign;
import feign.Request;
import feign.Response;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.cloud.openfeign.support.FeignHttpMessageConverters;
import org.springframework.cloud.openfeign.support.HttpMessageConverterCustomizer;
import org.springframework.cloud.openfeign.support.SpringDecoder;
import org.springframework.cloud.openfeign.support.SpringEncoder;
import org.springframework.cloud.openfeign.support.SpringMvcContract;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ManualRefundConsumerTest {
    private static final Path CONTRACTS = Path.of("../ecommerce-order/src/test/resources/contracts");
    private final AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
    private JsonMapper mapper;

    @BeforeEach
    void setUp() {
        context.register(JacksonConfig.class, FeignHttpMessageConverters.class);
        context.registerBean(HttpMessageConverterCustomizer.class, () -> converters ->
                converters.addFirst(new JacksonJsonHttpMessageConverter(context.getBean(JsonMapper.class))));
        context.refresh();
        mapper = context.getBean(JsonMapper.class);
    }

    @AfterEach
    void tearDown() {
        context.close();
    }

    @Test
    void refundBeforeShipment() throws IOException {
        assertRefund("before", new ManualRefundCommand("full-1", "cancel order", null, false));
    }

    @Test
    void refundAfterShipment() throws IOException {
        assertRefund("after", new ManualRefundCommand("partial-2", "damaged item", new BigDecimal("12.34"), true));
    }

    private void assertRefund(String sample, ManualRefundCommand command) throws IOException {
        var expected = mapper.readTree(Files.readAllBytes(CONTRACTS.resolve("manual-refund-request-v1.json")))
                .required(sample);
        var client = orderClient((request, options) -> {
            assertRequest(request, Request.HttpMethod.POST, "/api/v1/internal/orders/ORDER-1/manual-refunds");
            var contentTypes = request.headers().entrySet().stream()
                    .filter(entry -> HttpHeaders.CONTENT_TYPE.equalsIgnoreCase(entry.getKey()))
                    .flatMap(entry -> entry.getValue().stream()).toList();
            assertThat(contentTypes).singleElement().satisfies(value ->
                    assertThat(MediaType.APPLICATION_JSON.equalsTypeAndSubtype(MediaType.parseMediaType(value))).isTrue());
            assertThat(mapper.readTree(request.body())).isEqualTo(expected);
            return response(request, "{\"code\":200,\"message\":\"success\"}".getBytes(StandardCharsets.UTF_8));
        });

        Result<Void> result = client.requestManualRefund("ORDER-1", command);
        assertSuccess(result);
        assertThat(result.getData()).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"REJECTED", "PENDING", "UNKNOWN"})
    void manualRefundState(String state) throws IOException {
        var body = mapper.readTree(Files.readAllBytes(CONTRACTS.resolve("manual-refund-state-v1.json")))
                .required(state);
        var client = orderClient((request, options) -> {
            assertRequest(request, Request.HttpMethod.GET, "/api/v1/internal/orders/ORDER-2/manual-refunds/partial-2");
            assertThat(request.body()).isNull();
            return response(request, mapper.writeValueAsBytes(body));
        });

        Result<String> result = client.manualRefundState("ORDER-2", "partial-2");
        assertSuccess(result);
        assertThat(result.getData()).isEqualTo(state);
    }

    private OrderClient orderClient(Client transport) {
        var converters = context.getBeanProvider(FeignHttpMessageConverters.class);
        return Feign.builder().contract(new SpringMvcContract())
                .encoder(new SpringEncoder(converters))
                .decoder(new SpringDecoder(converters))
                .client(transport).target(OrderClient.class, "http://order");
    }

    private static void assertRequest(Request request, Request.HttpMethod method, String path) {
        var uri = URI.create(request.url());
        assertThat(request.httpMethod()).isEqualTo(method);
        assertThat(uri.getRawPath()).isEqualTo(path);
        assertThat(uri.getRawQuery()).isNull();
    }

    private static Response response(Request request, byte[] body) {
        return Response.builder().request(request).status(200)
                .headers(Map.of(HttpHeaders.CONTENT_TYPE, List.of(MediaType.APPLICATION_JSON_VALUE)))
                .body(body).build();
    }

    private static void assertSuccess(Result<?> result) {
        assertThat(result.getCode()).isEqualTo(200);
        assertThat(result.getMessage()).isEqualTo("success");
    }
}

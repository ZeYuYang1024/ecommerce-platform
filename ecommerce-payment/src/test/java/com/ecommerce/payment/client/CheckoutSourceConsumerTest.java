package com.ecommerce.payment.client;

import com.ecommerce.common.config.JacksonConfig;
import com.ecommerce.common.checkout.CheckoutV2;
import com.ecommerce.common.result.Result;
import feign.FeignException;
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
import org.springframework.cloud.openfeign.support.SpringMvcContract;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class CheckoutSourceConsumerTest {
    private static final String TOKEN = "test-payment-source-0123456789abcdef";
    private final AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();

    @BeforeEach
    void setUp() {
        context.register(JacksonConfig.class, FeignHttpMessageConverters.class);
        context.registerBean(HttpMessageConverterCustomizer.class, () -> converters ->
                converters.addFirst(new JacksonJsonHttpMessageConverter(context.getBean(JsonMapper.class))));
        context.refresh();
    }

    @AfterEach
    void tearDown() {
        context.close();
    }

    @Test
    void decodesCommittedV2Source() {
        var client = client(200, """
                {"code":200,"message":"success","data":{
                  "orderNo":"C1001","userId":42,"origin":"V2","phase":"ACCEPTED",
                  "generation":null,"intentId":"intent-1","decision":"COMMIT","decisionVersion":7,
                  "assetHashes":{
                    "POINTS":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
                    "COUPON":"bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"
                  },"userCouponId":91,"points":300}}
                """);

        assertSource(client.source("C1001", TOKEN), new CheckoutV2.Source(
                "C1001", 42, CheckoutV2.Origin.V2, CheckoutV2.Phase.ACCEPTED,
                null, "intent-1", CheckoutV2.Decision.COMMIT, 7L,
                Map.of(CheckoutV2.Asset.POINTS, "a".repeat(64), CheckoutV2.Asset.COUPON, "b".repeat(64)),
                91L, 300));
    }

    @Test
    void decodesCommittedV2SourceWithLargeStringIds() {
        var client = client(200, """
                {"code":200,"message":"success","data":{
                  "orderNo":"C1001","userId":"9007199254740993","origin":"V2","phase":"ACCEPTED",
                  "generation":null,"intentId":"intent-1","decision":"COMMIT","decisionVersion":"9007199254740995",
                  "assetHashes":{
                    "POINTS":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
                    "COUPON":"bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"
                  },"userCouponId":"9007199254740997","points":300}}
                """);

        assertSource(client.source("C1001", TOKEN), new CheckoutV2.Source(
                "C1001", 9007199254740993L, CheckoutV2.Origin.V2, CheckoutV2.Phase.ACCEPTED,
                null, "intent-1", CheckoutV2.Decision.COMMIT, 9007199254740995L,
                Map.of(CheckoutV2.Asset.POINTS, "a".repeat(64), CheckoutV2.Asset.COUPON, "b".repeat(64)),
                9007199254740997L, 300));
    }

    @Test
    void decodesCreatedLegacySource() {
        var client = client(200, """
                {"code":200,"message":"success","data":{
                  "orderNo":"C1001","userId":43,"origin":"LEGACY","phase":"CREATED",
                  "generation":"gen-1","intentId":null,"decision":null,"decisionVersion":null,
                  "assetHashes":{},"userCouponId":null,"points":0}}
                """);

        assertSource(client.source("C1001", TOKEN), new CheckoutV2.Source(
                "C1001", 43, CheckoutV2.Origin.LEGACY, CheckoutV2.Phase.CREATED,
                "gen-1", null, null, null, Map.of(), null, 0));
    }

    private static void assertSource(Result<CheckoutV2.Source> result, CheckoutV2.Source expected) {
        assertThat(result.getCode()).isEqualTo(200);
        assertThat(result.getMessage()).isEqualTo("success");
        assertThat(result.getData()).isEqualTo(expected);
    }

    @ParameterizedTest
    @ValueSource(ints = {403, 404})
    void preservesEmptyErrorStatus(int status) {
        var client = client(status, "");
        var error = org.junit.jupiter.api.Assertions.assertThrows(FeignException.class,
                () -> client.source("C1001", TOKEN));
        assertThat(error.status()).isEqualTo(status);
    }

    private CheckoutSourceClient client(int status, String body) {
        return Feign.builder().contract(new SpringMvcContract())
                .decoder(new SpringDecoder(context.getBeanProvider(FeignHttpMessageConverters.class)))
                .client((request, options) -> {
                    var uri = URI.create(request.url());
                    assertThat(request.httpMethod()).isEqualTo(Request.HttpMethod.GET);
                    assertThat(uri.getRawPath()).isEqualTo("/internal/checkout/v2/sources/C1001");
                    assertThat(uri.getRawQuery()).isNull();
                    assertThat(request.body()).isNull();
                    var tokens = request.headers().entrySet().stream()
                            .filter(entry -> "X-Checkout-Token".equalsIgnoreCase(entry.getKey()))
                            .flatMap(entry -> entry.getValue().stream()).toList();
                    assertThat(tokens).containsExactly(TOKEN);
                    return Response.builder().request(request).status(status)
                            .headers(Map.of(HttpHeaders.CONTENT_TYPE, List.of(MediaType.APPLICATION_JSON_VALUE)))
                            .body(body, StandardCharsets.UTF_8).build();
                }).target(CheckoutSourceClient.class, "http://order");
    }
}

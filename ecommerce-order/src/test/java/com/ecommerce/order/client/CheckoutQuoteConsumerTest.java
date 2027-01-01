package com.ecommerce.order.client;

import com.ecommerce.common.checkout.CheckoutV2.Quote;
import com.ecommerce.common.checkout.CheckoutV2.QuoteRequest;
import com.ecommerce.common.result.Result;
import feign.Feign;
import feign.Request;
import feign.Response;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.openfeign.support.SpringMvcContract;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.ParameterizedTypeReference;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class CheckoutQuoteConsumerTest {
    private static final String SUCCESS = """
            {"code":200,"message":"success","data":{
              "request":{"userId":"7","userCouponId":"81","originalTotal":40.35,
                         "merchantSubtotals":{"23":28.01,"11":12.34}},
              "templateId":"42",
              "ruleHash":"bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb",
              "discount":3.25,"validUntil":"2035-01-01T00:00:00Z"}}
            """;

    @Test
    void sendsMerchantSubtotalsAndDecodesCouponQuote() {
        try (var context = JsonClientTestSupport.clientContext()) {
            var mapper = context.getBean(JsonMapper.class);
            var requests = new ArrayList<Request>();
            var client = client(context, requests);
            var subtotals = Map.of(23L, new BigDecimal("28.01"), 11L, new BigDecimal("12.34"));

            Result<Quote> result = client.quote("test-quote-token",
                    new QuoteRequest(7L, 81L, new BigDecimal("40.35"), subtotals));

            assertThat(requests).hasSize(1);
            var request = requests.getFirst();
            assertThat(request.httpMethod()).isEqualTo(Request.HttpMethod.POST);
            assertThat(request.url()).isEqualTo("http://ecommerce-coupon/internal/checkout/v2/coupons/quote");
            var tokens = request.headers().entrySet().stream()
                    .filter(entry -> "X-Checkout-Token".equalsIgnoreCase(entry.getKey()))
                    .flatMap(entry -> entry.getValue().stream())
                    .toList();
            assertThat(tokens).containsExactly("test-quote-token");
            JsonClientTestSupport.assertJsonContentType(request.headers());
            assertThat(mapper.readTree(request.body())).isEqualTo(mapper.readTree("""
                    {"userId":"7","userCouponId":"81","originalTotal":40.35,
                     "merchantSubtotals":{"23":28.01,"11":12.34}}
                    """));

            assertThat(result.getCode()).isEqualTo(200);
            assertThat(result.getMessage()).isEqualTo("success");
            var quote = result.getData();
            assertThat(quote.request().userId()).isEqualTo(7L);
            assertThat(quote.request().userCouponId()).isEqualTo(81L);
            assertThat(quote.request().originalTotal()).isEqualTo(new BigDecimal("40.35"));
            assertThat(quote.request().merchantSubtotals()).isEqualTo(subtotals);
            assertThat(quote.templateId()).isEqualTo(42L);
            assertThat(quote.ruleHash()).isEqualTo("b".repeat(64));
            assertThat(quote.discount()).isEqualTo(new BigDecimal("3.25"));
            assertThat(quote.validUntil()).isEqualTo(Instant.parse("2035-01-01T00:00:00Z"));
        }
    }

    @Test
    void preservesLargeQuoteIdsAndAdjacentMerchantKeys() {
        try (var context = JsonClientTestSupport.clientContext()) {
            var mapper = context.getBean(JsonMapper.class);
            var requests = new ArrayList<Request>();
            var client = client(context, requests, """
                    {"code":200,"message":"success","data":{
                      "request":{"userId":"9007199254740995","userCouponId":"9007199254740997","originalTotal":40.35,
                                 "merchantSubtotals":{"9007199254740992":28.01,"9007199254740993":12.34}},
                      "templateId":"9007199254740999",
                      "ruleHash":"bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb",
                      "discount":3.25,"validUntil":"2035-01-01T00:00:00Z"}}
                    """);
            var request = new QuoteRequest(9007199254740995L, 9007199254740997L, new BigDecimal("40.35"),
                    Map.of(9007199254740992L, new BigDecimal("28.01"), 9007199254740993L, new BigDecimal("12.34")));

            Result<Quote> result = client.quote("test-quote-token", request);

            assertThat(requests).hasSize(1);
            var reader = mapper.reader().with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);
            assertThat(reader.readTree(requests.getFirst().body())).isEqualTo(reader.readTree("""
                    {"userId":"9007199254740995","userCouponId":"9007199254740997","originalTotal":40.35,
                     "merchantSubtotals":{"9007199254740992":28.01,"9007199254740993":12.34}}
                    """));

            assertThat(result.getCode()).isEqualTo(200);
            assertThat(result.getMessage()).isEqualTo("success");
            assertThat(result.getData()).isEqualTo(new Quote(request, 9007199254740999L, "b".repeat(64),
                    new BigDecimal("3.25"), Instant.parse("2035-01-01T00:00:00Z")));
        }
    }

    private static CheckoutPeers.Coupon client(AnnotationConfigApplicationContext context, List<Request> requests) {
        return client(context, requests, SUCCESS);
    }

    private static CheckoutPeers.Coupon client(AnnotationConfigApplicationContext context, List<Request> requests,
                                               String responseBody) {
        var mapper = context.getBean(JsonMapper.class);
        return Feign.builder()
                .contract(new SpringMvcContract())
                .encoder(JsonClientTestSupport.encoder(context))
                .client((request, options) -> {
                    requests.add(request);
                    return Response.builder().request(request).status(200).reason("OK")
                            .body(responseBody, StandardCharsets.UTF_8).build();
                })
                .decoder((response, type) -> {
                    assertThat(type).isEqualTo(new ParameterizedTypeReference<Result<Quote>>() {}.getType());
                    return mapper.readValue(response.body().asInputStream(), mapper.constructType(type));
                })
                .target(CheckoutPeers.Coupon.class, "http://ecommerce-coupon");
    }
}

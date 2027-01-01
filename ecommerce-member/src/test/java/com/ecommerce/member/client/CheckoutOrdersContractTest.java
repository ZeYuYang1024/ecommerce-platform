package com.ecommerce.member.client;

import com.ecommerce.common.checkout.CheckoutV2.*;
import com.ecommerce.common.config.JacksonConfig;
import com.ecommerce.common.result.Result;
import feign.Feign;
import feign.Request;
import feign.Response;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.openfeign.support.SpringMvcContract;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.ParameterizedTypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;

class CheckoutOrdersContractTest {
    @Test
    void sourceDecodesAcceptedOrderWithAssetHashes() {
        var token = "A".repeat(32);
        var json = """
                {"code":200,"message":"success","data":{
                  "orderNo":"S1","userId":"9007199254740993","origin":"V2","phase":"ACCEPTED",
                  "generation":null,"intentId":"I1","decision":"COMMIT","decisionVersion":"1",
                  "assetHashes":{"POINTS":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
                                 "COUPON":"bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"},
                  "userCouponId":"9007199254740995","points":100}}
                """;

        var source = fetch(client -> client.source("S1", token), "/internal/checkout/v2/sources/S1",
                token, json, new ParameterizedTypeReference<Result<Source>>() {});

        assertThat(source).isEqualTo(new Source("S1", 9007199254740993L, Origin.V2, Phase.ACCEPTED,
                null, "I1", Decision.COMMIT, 1L,
                Map.of(Asset.POINTS, "a".repeat(64), Asset.COUPON, "b".repeat(64)), 9007199254740995L, 100));
    }

    @Test
    void outcomeDecodesPaidOrderWithPartialRefund() {
        var token = "B".repeat(32);
        var json = """
                {"code":200,"message":"success","data":{
                  "orderNo":"O2","intentId":"I2","userId":"9007199254740997","revision":"3",
                  "target":"PAID","acceptedPaid":true,"cancelledOnce":false,"releaseCoupon":false,
                  "userCouponId":"9007199254740999","points":200,"paidAmount":100.00,
                  "refundOrigin":"manual","refundTotal":42.34,"fullSuccess":false,"refundNos":["R1","R2"]}}
                """;

        var outcome = fetch(client -> client.outcome("O2", token), "/internal/checkout/v2/outcomes/O2",
                token, json, new ParameterizedTypeReference<Result<Outcome>>() {});

        assertThat(outcome).isEqualTo(new Outcome("O2", "I2", 9007199254740997L, 3L, Target.PAID,
                true, false, false, 9007199254740999L, 200, new BigDecimal("100.00"),
                "manual", new BigDecimal("42.34"), false, Set.of("R1", "R2")));
    }

    private static <T> T fetch(Function<CheckoutOrders, Result<T>> call, String path, String token,
                               String json, ParameterizedTypeReference<Result<T>> expectedType) {
        try (var context = new AnnotationConfigApplicationContext(JacksonConfig.class)) {
            var mapper = context.getBean(JsonMapper.class);
            var requests = new ArrayList<Request>();
            var client = Feign.builder()
                    .contract(new SpringMvcContract())
                    .client((request, options) -> {
                        requests.add(request);
                        return Response.builder().request(request).status(200).reason("OK")
                                .body(json, StandardCharsets.UTF_8).build();
                    })
                    .decoder((response, type) -> {
                        assertThat(type).isEqualTo(expectedType.getType());
                        return mapper.readValue(response.body().asInputStream(), mapper.constructType(type));
                    })
                    .target(CheckoutOrders.class, "http://ecommerce-order");

            var result = call.apply(client);

            assertThat(requests).hasSize(1);
            var request = requests.getFirst();
            assertThat(request.httpMethod()).isEqualTo(Request.HttpMethod.GET);
            assertThat(request.headers().entrySet().stream()
                    .filter(entry -> entry.getKey().equalsIgnoreCase("X-Checkout-Token"))
                    .flatMap(entry -> entry.getValue().stream()).toList()).containsExactly(token);
            assertThat(request.body()).isNull();
            var uri = URI.create(request.url());
            assertThat(uri.getRawPath()).isEqualTo(path);
            assertThat(uri.getRawQuery()).isNull();
            assertThat(result.getCode()).isEqualTo(200);
            assertThat(result.getMessage()).isEqualTo("success");
            assertThat(result.getData()).isNotNull();
            return result.getData();
        }
    }
}

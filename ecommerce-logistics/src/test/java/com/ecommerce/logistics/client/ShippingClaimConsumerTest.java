package com.ecommerce.logistics.client;

import com.ecommerce.common.result.Result;
import feign.Feign;
import feign.Request;
import feign.Response;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.cloud.openfeign.support.SpringMvcContract;
import org.springframework.web.util.UriComponentsBuilder;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ShippingClaimConsumerTest {
    private static final Map<String, List<String>> SHIPPING_NO = Map.of("shippingNo", List.of("SN-17"));
    private final List<Request> requests = new ArrayList<>();
    private final OrderClient client = Feign.builder()
            .contract(new SpringMvcContract())
            .client((request, options) -> {
                requests.add(request);
                return Response.builder().request(request).status(200).reason("OK").build();
            })
            .decoder((response, type) -> Result.ok())
            .target(OrderClient.class, "http://ecommerce-order");

    private static String path(long orderId) {
        return "/api/v1/internal/orders/" + orderId + "/shipping-claim";
    }

    @ParameterizedTest
    @CsvSource({
            "42, 93",
            "9007199254740993, 9007199254740995",
            "9223372036854775807, 9007199254740993"
    })
    void claimIncludesShippingIdAndManagedFlag(long orderId, long shippingId) {
        client.claimShipping(orderId, "SN-17", shippingId, true);
        assertRequest(Request.HttpMethod.PUT, path(orderId), Map.of(
                "shippingNo", List.of("SN-17"),
                "shippingId", List.of(Long.toString(shippingId)),
                "managed", List.of("true")));
    }

    @ParameterizedTest
    @ValueSource(longs = {42L, 9007199254740993L, Long.MAX_VALUE})
    void confirmShipping(long orderId) {
        client.confirmShipping(orderId, "SN-17");
        assertRequest(Request.HttpMethod.PUT, path(orderId) + "/confirm", SHIPPING_NO);
    }

    @ParameterizedTest
    @ValueSource(longs = {42L, 9007199254740993L, Long.MAX_VALUE})
    void releaseUnconfirmedShipping(long orderId) {
        client.releaseShipping(orderId, "SN-17");
        assertRequest(Request.HttpMethod.DELETE, path(orderId), SHIPPING_NO);
    }

    @ParameterizedTest
    @ValueSource(longs = {42L, 9007199254740993L, Long.MAX_VALUE})
    void releaseCancelledShipping(long orderId) {
        client.releaseCancelledShipping(orderId, "SN-17");
        assertRequest(Request.HttpMethod.DELETE, path(orderId) + "/cancelled", SHIPPING_NO);
    }

    private void assertRequest(Request.HttpMethod method, String path, Map<String, List<String>> query) {
        assertThat(requests).hasSize(1);
        Request request = requests.getFirst();
        var uri = UriComponentsBuilder.fromUriString(request.url()).build();
        assertThat(request.httpMethod()).isEqualTo(method);
        assertThat(uri.getPath()).isEqualTo(path);
        assertThat(uri.getQueryParams()).isEqualTo(query);
    }
}

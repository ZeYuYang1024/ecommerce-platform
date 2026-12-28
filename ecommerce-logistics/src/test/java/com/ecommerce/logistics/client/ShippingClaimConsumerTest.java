package com.ecommerce.logistics.client;

import com.ecommerce.common.result.Result;
import feign.Feign;
import feign.Request;
import feign.Response;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.openfeign.support.SpringMvcContract;
import org.springframework.web.util.UriComponentsBuilder;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ShippingClaimConsumerTest {
    private static final String BASE = "/api/v1/internal/orders/42/shipping-claim";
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

    @Test
    void claimIncludesShippingIdAndManagedFlag() {
        client.claimShipping(42L, "SN-17", 93L, true);
        assertRequest(Request.HttpMethod.PUT, BASE, Map.of(
                "shippingNo", List.of("SN-17"), "shippingId", List.of("93"), "managed", List.of("true")));
    }

    @Test
    void confirmShipping() {
        client.confirmShipping(42L, "SN-17");
        assertRequest(Request.HttpMethod.PUT, BASE + "/confirm", SHIPPING_NO);
    }

    @Test
    void releaseUnconfirmedShipping() {
        client.releaseShipping(42L, "SN-17");
        assertRequest(Request.HttpMethod.DELETE, BASE, SHIPPING_NO);
    }

    @Test
    void releaseCancelledShipping() {
        client.releaseCancelledShipping(42L, "SN-17");
        assertRequest(Request.HttpMethod.DELETE, BASE + "/cancelled", SHIPPING_NO);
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

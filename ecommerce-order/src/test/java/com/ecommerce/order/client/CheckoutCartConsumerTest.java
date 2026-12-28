package com.ecommerce.order.client;

import com.ecommerce.common.config.JacksonConfig;
import com.ecommerce.common.dto.CheckoutCartLine;
import com.ecommerce.common.result.Result;
import feign.Feign;
import feign.Request;
import feign.Response;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.openfeign.support.SpringMvcContract;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class CheckoutCartConsumerTest {
    @Test
    void sendsPurchasedLinesWithUserHeaderAndOrderPath() throws IOException {
        var sample = Path.of("../ecommerce-cart/src/test/resources/contracts/checkout-cart-lines-v1.json");
        try (var context = new AnnotationConfigApplicationContext(JacksonConfig.class)) {
            var mapper = context.getBean(JsonMapper.class);
            var requests = new ArrayList<Request>();
            var client = Feign.builder()
                    .contract(new SpringMvcContract())
                    .encoder((body, type, template) -> template.body(mapper.writeValueAsString(body)))
                    .client((request, options) -> {
                        requests.add(request);
                        return Response.builder().request(request).status(200).reason("OK").build();
                    })
                    .decoder((response, type) -> Result.ok())
                    .target(CartClient.class, "http://ecommerce-cart");

            client.removePurchased(17L, 42L, List.of(
                    new CheckoutCartLine(9007199254740993L, 2, "line-a", 0L),
                    new CheckoutCartLine(57L, 3, "line-b", 7L)));

            assertThat(requests).hasSize(1);
            var request = requests.getFirst();
            assertThat(request.httpMethod()).isEqualTo(Request.HttpMethod.POST);
            assertThat(request.url()).isEqualTo("http://ecommerce-cart/internal/cart/orders/42");
            assertThat(request.headers().get("X-User-Id")).containsExactly("17");
            assertThat(mapper.readTree(request.body())).isEqualTo(mapper.readTree(Files.readAllBytes(sample)));
        }
    }
}

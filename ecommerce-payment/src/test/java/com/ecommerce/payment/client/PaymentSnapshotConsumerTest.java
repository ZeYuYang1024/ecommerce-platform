package com.ecommerce.payment.client;

import com.ecommerce.common.config.JacksonConfig;
import feign.Feign;
import feign.Request;
import feign.Response;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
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
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class PaymentSnapshotConsumerTest {
    private static final String ORDER_NO = "CE0491A927DFA8F556DEBED0371FD684";
    private static final Path SAMPLES = Path.of("../ecommerce-order/src/test/resources/order-phase1/http");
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
    void decodesPaymentSnapshotForBuyer() {
        var client = client(55L, "payment-projection.json");
        var result = client.getOrderByOrderNo(ORDER_NO, 55L);

        assertThat(result.getCode()).isEqualTo(200);
        assertThat(result.getMessage()).isEqualTo("success");
        var order = result.getData();
        assertThat(order).isNotNull();
        assertThat(order.getId()).isEqualTo(2136528906239479808L);
        assertThat(order.getUserId()).isEqualTo(55L);
        assertThat(order.getOrderNo()).isEqualTo(ORDER_NO);
        assertThat(order.getTotalAmount()).isEqualByComparingTo("20.00");
        assertThat(order.getStatus()).isZero();
        assertThat(order.getPaymentExpiresAt()).isEqualTo(LocalDateTime.of(2026, 12, 25, 18, 56));
    }

    @Test
    void preservesBusinessNotFoundForOtherBuyer() {
        var client = client(42L, "payment-other-buyer.json");
        var result = client.getOrderByOrderNo(ORDER_NO, 42L);

        assertThat(result.getCode()).isEqualTo(404);
        assertThat(result.getMessage()).isEqualTo("order not found");
        assertThat(result.getData()).isNull();
    }

    private OrderClient client(long expectedUserId, String sample) {
        return Feign.builder().contract(new SpringMvcContract())
                .decoder(new SpringDecoder(context.getBeanProvider(FeignHttpMessageConverters.class)))
                .client((request, options) -> {
                    var uri = URI.create(request.url());
                    assertThat(request.httpMethod()).isEqualTo(Request.HttpMethod.GET);
                    assertThat(uri.getRawPath()).isEqualTo("/api/v1/internal/orders/no/" + ORDER_NO);
                    assertThat(uri.getRawQuery()).isEqualTo("userId=" + expectedUserId);
                    assertThat(request.body()).isNull();
                    return Response.builder().request(request).status(200)
                            .headers(Map.of(HttpHeaders.CONTENT_TYPE, List.of(MediaType.APPLICATION_JSON_VALUE)))
                            .body(Files.readAllBytes(SAMPLES.resolve(sample))).build();
                }).target(OrderClient.class, "http://order");
    }
}

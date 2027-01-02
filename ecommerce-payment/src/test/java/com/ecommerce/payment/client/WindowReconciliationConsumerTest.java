package com.ecommerce.payment.client;

import com.ecommerce.common.config.JacksonConfig;
import com.ecommerce.common.dto.ReconOrderVO;
import com.ecommerce.common.result.Result;
import feign.Feign;
import feign.Request;
import feign.Response;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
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

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class WindowReconciliationConsumerTest {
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
    void decodesOrderInWindow() {
        var result = fetchWindow("""
                {"code":200,"message":"success","data":[
                  {"orderNo":"9007199254740993","amount":123.45,"status":2,"updatedAt":"2026-03-04 15:06:07"}
                ]}
                """);

        assertThat(result.getCode()).isEqualTo(200);
        assertThat(result.getData()).singleElement().isInstanceOfSatisfying(ReconOrderVO.class, row -> {
            assertThat(row.getOrderNo()).isEqualTo("9007199254740993");
            assertThat(row.getAmount()).isEqualByComparingTo("123.45");
            assertThat(row.getStatus()).isEqualTo(2);
            assertThat(row.getUpdatedAt()).isEqualTo(LocalDateTime.of(2026, 3, 4, 15, 6, 7));
        });
    }

    @Test
    void decodesEmptyWindow() {
        var result = fetchWindow("""
                {"code":200,"message":"success","data":[]}
                """);

        assertThat(result.getCode()).isEqualTo(200);
        assertThat(result.getData()).isEmpty();
    }

    private Result<List<ReconOrderVO>> fetchWindow(String responseBody) {
        String start = LocalDateTime.of(2026, 3, 4, 12, 3, 4).toString();
        String end = LocalDateTime.of(2026, 3, 4, 16, 7, 8).toString();
        var converters = context.getBeanProvider(FeignHttpMessageConverters.class);
        var client = Feign.builder().contract(new SpringMvcContract())
                .encoder(new SpringEncoder(converters))
                .decoder(new SpringDecoder(converters))
                .client((request, options) -> {
                    assertThat(request.httpMethod()).isEqualTo(Request.HttpMethod.GET);
                    URI uri = URI.create(request.url());
                    assertThat(uri.getRawPath()).isEqualTo("/api/v1/admin/orders/recon");
                    assertThat(uri.getRawQuery()).isNotNull();
                    var params = Arrays.stream(uri.getRawQuery().split("&", -1))
                            .map(WindowReconciliationConsumerTest::decodeParam).toList();
                    assertThat(params).containsExactlyInAnyOrder(Map.entry("start", start), Map.entry("end", end));
                    assertThat(request.body()).isNullOrEmpty();
                    return Response.builder().request(request).status(200)
                            .headers(Map.of(HttpHeaders.CONTENT_TYPE, List.of(MediaType.APPLICATION_JSON_VALUE)))
                            .body(responseBody, StandardCharsets.UTF_8).build();
                }).target(OrderClient.class, "http://order");
        return client.getOrdersForRecon(start, end);
    }

    private static Map.Entry<String, String> decodeParam(String param) {
        String[] pair = param.split("=", 2);
        assertThat(pair).hasSize(2);
        return Map.entry(URLDecoder.decode(pair[0], StandardCharsets.UTF_8),
                URLDecoder.decode(pair[1], StandardCharsets.UTF_8));
    }
}

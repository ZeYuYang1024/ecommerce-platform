package com.ecommerce.order.client;

import com.ecommerce.common.config.JacksonConfig;
import com.ecommerce.common.result.Result;
import feign.Feign;
import feign.Request;
import feign.Response;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.cloud.openfeign.support.SpringMvcContract;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;

import static org.assertj.core.api.Assertions.assertThat;

class CancelUnshippedConsumerTest {
    private final AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext(JacksonConfig.class);
    private final JsonMapper mapper = context.getBean(JsonMapper.class);

    @AfterEach
    void closeContext() {
        context.close();
    }

    @Test
    void requiresShippingIdOnInternalPut() throws Exception {
        var method = WarehouseShipmentClient.class.getMethod("cancelUnshipped", Long.class);
        assertThat(method.getAnnotation(PutMapping.class).value())
                .containsExactly("/api/v1/internal/warehouse/outbounds/shipping/{shippingId}/cancel-unshipped");
        var variable = method.getParameters()[0].getAnnotation(PathVariable.class);
        assertThat(variable.value()).isEqualTo("shippingId");
        assertThat(variable.required()).isTrue();

        var type = mapper.constructType(method.getGenericReturnType());
        assertThat(type.getRawClass()).isEqualTo(Result.class);
        assertThat(type.containedType(0).getRawClass()).isEqualTo(Boolean.class);
    }

    @ParameterizedTest
    @CsvSource({"releasable,true", "retained,false"})
    void decodesWarehouseDecision(String scenario, boolean expected) throws Exception {
        var sample = Path.of(System.getProperty("basedir", "."), "..", "ecommerce-warehouse",
                "src/test/resources/contracts/cancel-unshipped-v1.json");
        var envelope = mapper.readTree(Files.readAllBytes(sample)).required(scenario);
        var result = cancel(mapper.writeValueAsBytes(envelope));

        assertThat(result.getCode()).isEqualTo(200);
        assertThat(result.getMessage()).isEqualTo("success");
        assertThat(result.getData()).isEqualTo(expected);
    }

    @Test
    void decodesBusinessFailureWithHttpOk() {
        var result = cancel("""
                {"code":409,"message":"outbound conflict","data":null}
                """.getBytes(StandardCharsets.UTF_8));

        assertThat(result.getCode()).isEqualTo(409);
        assertThat(result.getMessage()).isEqualTo("outbound conflict");
        assertThat(result.getData()).isNull();
    }

    private Result<Boolean> cancel(byte[] json) {
        var requests = new ArrayList<Request>();
        var client = Feign.builder()
                .contract(new SpringMvcContract())
                .client((request, options) -> {
                    requests.add(request);
                    return Response.builder().request(request).status(200).reason("OK").body(json).build();
                })
                .decoder((response, type) -> mapper.readValue(
                        response.body().asInputStream(), mapper.constructType(type)))
                .target(WarehouseShipmentClient.class, "http://ecommerce-warehouse");

        var result = client.cancelUnshipped(9007199254740993L);

        assertThat(requests).hasSize(1);
        var request = requests.getFirst();
        assertThat(request.httpMethod()).isEqualTo(Request.HttpMethod.PUT);
        assertThat(request.url()).isEqualTo(
                "http://ecommerce-warehouse/api/v1/internal/warehouse/outbounds/shipping/9007199254740993/cancel-unshipped");
        assertThat(request.body()).isNull();
        return result;
    }
}

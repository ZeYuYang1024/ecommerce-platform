package com.ecommerce.order.client;

import com.ecommerce.common.config.JacksonConfig;
import com.ecommerce.order.client.dto.MemberPointsReserveRequest;
import com.ecommerce.order.client.dto.MemberPointsReserveResponse;
import com.ecommerce.common.result.Result;
import feign.Feign;
import feign.Request;
import feign.Response;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.openfeign.support.FeignHttpMessageConverters;
import org.springframework.cloud.openfeign.support.HttpMessageConverterCustomizer;
import org.springframework.cloud.openfeign.support.SpringEncoder;
import org.springframework.cloud.openfeign.support.SpringMvcContract;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class PointsReserveConsumerTest {
    @Test
    void sendsPointsReservationWithStringUserId() throws IOException {
        var sample = Path.of("../ecommerce-member/src/test/resources/contracts/points-reserve-v1.json");
        var successBody = Files.readAllBytes(sample.resolveSibling("points-reserve-success-v1.json"));
        try (var context = clientContext()) {
            var mapper = context.getBean(JsonMapper.class);
            var requests = new ArrayList<Request>();
            var client = memberClient(context, requests, successBody);

            var result = client.reservePoints(new MemberPointsReserveRequest(
                    9007199254740993L, "ORD-42", "ORDER_DEDUCTION", 350, "reserve:ORD-42"));

            assertSuccessfulReservation(result);
            assertThat(requests).hasSize(1);
            var request = requests.getFirst();
            assertThat(request.httpMethod()).isEqualTo(Request.HttpMethod.POST);
            assertThat(request.url()).isEqualTo("http://ecommerce-member/api/v1/internal/member/points/reservations");
            var contentTypes = request.headers().entrySet().stream()
                    .filter(entry -> HttpHeaders.CONTENT_TYPE.equalsIgnoreCase(entry.getKey()))
                    .flatMap(entry -> entry.getValue().stream())
                    .toList();
            assertThat(contentTypes).as("Content-Type").singleElement().satisfies(value ->
                    assertThat(MediaType.APPLICATION_JSON.equalsTypeAndSubtype(MediaType.parseMediaType(value)))
                            .as("Expected application/json Content-Type, got %s", value).isTrue());
            var actual = mapper.readTree(request.body());
            assertThat(actual.at("/userId").isString()).as("userId must be a JSON string").isTrue();
            assertThat(actual.at("/points").isIntegralNumber()).as("points must be a JSON integer").isTrue();
            assertThat(actual).isEqualTo(mapper.readTree(Files.readAllBytes(sample)));
        }
    }

    @Test
    void decodesSuccessfulReservationUsingClientReturnType() throws Exception {
        var sample = Path.of("../ecommerce-member/src/test/resources/contracts/points-reserve-success-v1.json");
        var method = MemberClient.class.getMethod("reservePoints", MemberPointsReserveRequest.class);
        try (var context = new AnnotationConfigApplicationContext(JacksonConfig.class)) {
            var mapper = context.getBean(JsonMapper.class);
            var bytes = Files.readAllBytes(sample);
            var tree = mapper.readTree(bytes);
            assertThat(tree.at("/code").isIntegralNumber())
                    .as("code must be a JSON integer").isTrue();
            assertThat(tree.at("/data/reservedPoints").isIntegralNumber())
                    .as("data.reservedPoints must be a JSON integer").isTrue();
            var type = mapper.getTypeFactory().constructType(method.getGenericReturnType());
            assertSuccessfulReservation(mapper.readValue(bytes, type));

            var extended = (ObjectNode) tree;
            extended.put("traceId", "trace-42");
            ((ObjectNode) extended.get("data")).put("remainingPoints", 650);
            assertSuccessfulReservation(mapper.readValue(mapper.writeValueAsBytes(extended), type));
        }
    }

    @Test
    void decodesInsufficientPointsFailure() throws IOException {
        var sample = Path.of("../ecommerce-member/src/test/resources/contracts/points-reserve-failure-v1.json");
        try (var context = clientContext()) {
            var client = memberClient(context, new ArrayList<>(), Files.readAllBytes(sample));
            var result = client.reservePoints(new MemberPointsReserveRequest(
                    9007199254740993L, "ORD-42", "ORDER_DEDUCTION", 350, "reserve:ORD-42"));

            assertThat(result).isNotNull();
            assertThat(result.getCode()).isEqualTo(10020010);
            assertThat(result.getMessage()).isEqualTo("积分不足");
            assertThat(result.getData()).isNull();
        }
    }

    private static AnnotationConfigApplicationContext clientContext() {
        var context = new AnnotationConfigApplicationContext();
        context.register(JacksonConfig.class, FeignHttpMessageConverters.class);
        context.registerBean(HttpMessageConverterCustomizer.class, () -> converters ->
                converters.addFirst(new JacksonJsonHttpMessageConverter(context.getBean(JsonMapper.class))));
        context.refresh();
        return context;
    }

    private static MemberClient memberClient(AnnotationConfigApplicationContext context,
                                             List<Request> requests, byte[] responseBody) {
        var mapper = context.getBean(JsonMapper.class);
        return Feign.builder()
                .contract(new SpringMvcContract())
                .encoder(new SpringEncoder(context.getBeanProvider(FeignHttpMessageConverters.class)))
                .client((request, options) -> {
                    requests.add(request);
                    return Response.builder().request(request).status(200).reason("OK")
                            .body(responseBody).build();
                })
                .decoder((response, type) -> mapper.readValue(
                        response.body().asInputStream(), mapper.getTypeFactory().constructType(type)))
                .target(MemberClient.class, "http://ecommerce-member");
    }

    private static void assertSuccessfulReservation(Result<?> result) {
        assertThat(result.getCode()).isEqualTo(200);
        assertThat(result.getMessage()).isEqualTo("success");
        assertThat(result.getData()).isInstanceOfSatisfying(MemberPointsReserveResponse.class, data -> {
            assertThat(data.getReservationNo()).isEqualTo("PR-42");
            assertThat(data.getReservedPoints()).isEqualTo(350);
            assertThat(data.getStatus()).isEqualTo("RESERVED");
        });
    }
}

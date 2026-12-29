package com.ecommerce.order.client;

import com.ecommerce.common.config.JacksonConfig;
import com.ecommerce.order.client.dto.MemberPointsReserveRequest;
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

import static org.assertj.core.api.Assertions.assertThat;

class PointsReserveConsumerTest {
    @Test
    void postsReservationAndDecodesSuccess() throws IOException {
        var contracts = Path.of("../ecommerce-member/src/test/resources/contracts");
        var responseBody = Files.readAllBytes(contracts.resolve("points-reserve-response-v1.json"));
        try (var context = new AnnotationConfigApplicationContext(JacksonConfig.class)) {
            var mapper = context.getBean(JsonMapper.class);
            var requests = new ArrayList<Request>();
            var client = Feign.builder()
                    .contract(new SpringMvcContract())
                    .encoder((body, type, template) -> template.body(mapper.writeValueAsString(body)))
                    .client((request, options) -> {
                        requests.add(request);
                        return Response.builder().request(request).status(200).reason("OK").body(responseBody).build();
                    })
                    .decoder((response, type) -> mapper.readValue(response.body().asInputStream(), mapper.constructType(type)))
                    .target(MemberClient.class, "http://ecommerce-member");

            var result = client.reservePoints(new MemberPointsReserveRequest(
                    9007199254740993L, "ORD-1", "ORDER_DEDUCTION", 120, "reserve:ORD-1"));

            assertThat(requests).hasSize(1);
            var request = requests.getFirst();
            assertThat(request.httpMethod()).isEqualTo(Request.HttpMethod.POST);
            assertThat(request.url()).isEqualTo("http://ecommerce-member/api/v1/internal/member/points/reservations");
            assertThat(mapper.readTree(request.body())).isEqualTo(
                    mapper.readTree(Files.readAllBytes(contracts.resolve("points-reserve-request-v1.json"))));
            assertThat(result.getCode()).isEqualTo(200);
            assertThat(result.getMessage()).isEqualTo("success");
            assertThat(result.getData()).isNotNull();
            assertThat(result.getData().getReservationNo()).isEqualTo("PR1");
            assertThat(result.getData().getReservedPoints()).isEqualTo(120);
            assertThat(result.getData().getStatus()).isEqualTo("RESERVED");
        }
    }
}

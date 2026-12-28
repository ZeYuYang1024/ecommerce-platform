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

import static org.assertj.core.api.Assertions.assertThat;

class PointsReserveConsumerTest {
    @Test
    void decodesReservationThroughMemberClient() throws IOException {
        var sample = Path.of("../ecommerce-member/src/test/resources/contracts/points-reserve-success-v1.json");
        try (var context = new AnnotationConfigApplicationContext(JacksonConfig.class)) {
            var mapper = context.getBean(JsonMapper.class);
            var client = Feign.builder()
                    .contract(new SpringMvcContract())
                    .encoder((body, type, template) -> template.body(mapper.writeValueAsString(body)))
                    .client((request, options) -> {
                        assertThat(request.httpMethod()).isEqualTo(Request.HttpMethod.POST);
                        assertThat(request.url()).isEqualTo("http://ecommerce-member/api/v1/internal/member/points/reservations");
                        return Response.builder().request(request).status(200).reason("OK")
                                .body(Files.readAllBytes(sample)).build();
                    })
                    .decoder((response, type) -> mapper.readValue(response.body().asInputStream(),
                            mapper.getTypeFactory().constructType(type)))
                    .target(MemberClient.class, "http://ecommerce-member");

            var result = client.reservePoints(new MemberPointsReserveRequest(
                    10001L, "ORD-1", "ORDER_DEDUCTION", 120, "reserve:ORD-1"));
            assertThat(result.getCode()).isEqualTo(200);
            assertThat(result.getMessage()).isEqualTo("success");
            assertThat(result.getData().getReservationNo()).isEqualTo("PR1");
            assertThat(result.getData().getReservedPoints()).isEqualTo(120);
            assertThat(result.getData().getStatus()).isEqualTo("RESERVED");
        }
    }
}

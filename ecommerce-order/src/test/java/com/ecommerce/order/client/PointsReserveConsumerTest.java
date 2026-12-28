package com.ecommerce.order.client;

import com.ecommerce.common.config.JacksonConfig;
import com.ecommerce.order.client.dto.MemberPointsReserveRequest;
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

import static org.assertj.core.api.Assertions.assertThat;

class PointsReserveConsumerTest {
    @Test
    void sendsPointsReservationWithStringUserId() throws IOException {
        var sample = Path.of("../ecommerce-member/src/test/resources/contracts/points-reserve-v1.json");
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
                    .target(MemberClient.class, "http://ecommerce-member");

            client.reservePoints(new MemberPointsReserveRequest(
                    9007199254740993L, "ORD-42", "ORDER_DEDUCTION", 350, "reserve:ORD-42"));

            assertThat(requests).hasSize(1);
            var request = requests.getFirst();
            assertThat(request.httpMethod()).isEqualTo(Request.HttpMethod.POST);
            assertThat(request.url()).isEqualTo("http://ecommerce-member/api/v1/internal/member/points/reservations");
            assertThat(mapper.readTree(request.body())).isEqualTo(mapper.readTree(Files.readAllBytes(sample)));
        }
    }
}

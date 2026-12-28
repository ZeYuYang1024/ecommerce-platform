package com.ecommerce.order.client;

import com.ecommerce.common.config.JacksonConfig;
import com.ecommerce.common.result.Result;
import com.ecommerce.order.client.dto.MemberPointsReserveRequest;
import com.ecommerce.order.client.dto.MemberPointsReserveResponse;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import tools.jackson.databind.json.JsonMapper;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

class PointsReserveConsumerTest {
    @Test
    void decodesReservedPoints() throws Exception {
        var method = MemberClient.class.getMethod("reservePoints", MemberPointsReserveRequest.class);
        var sample = Path.of(System.getProperty("basedir", "."), "..", "ecommerce-member",
                "src/test/resources/contracts/points-reserve-v1.json");
        var bytes = Files.readAllBytes(sample);
        try (var context = new AnnotationConfigApplicationContext(JacksonConfig.class)) {
            var mapper = context.getBean(JsonMapper.class);
            var wire = mapper.readTree(bytes);
            assertThat(wire.at("/code").isIntegralNumber()).as("code").isTrue();
            assertThat(wire.at("/data/reservationNo").isString()).as("reservationNo").isTrue();
            assertThat(wire.at("/data/reservedPoints").isIntegralNumber()).as("reservedPoints").isTrue();
            assertThat(wire.at("/data/status").isString()).as("status").isTrue();

            var type = mapper.constructType(method.getGenericReturnType());
            Result<MemberPointsReserveResponse> result = mapper.readValue(bytes, type);
            assertThat(result.getCode()).isEqualTo(200);
            var data = result.getData();
            assertThat(data).isNotNull();
            assertThat(data.getReservationNo()).isEqualTo("PR1");
            assertThat(data.getReservedPoints()).isEqualTo(120);
            assertThat(data.getStatus()).isEqualTo("RESERVED");
        }
    }
}

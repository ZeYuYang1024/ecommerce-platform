package com.ecommerce.order.client;

import com.ecommerce.common.config.JacksonConfig;
import com.ecommerce.common.result.Result;
import com.ecommerce.order.client.dto.MemberPointsReserveRequest;
import com.ecommerce.order.client.dto.MemberPointsReserveResponse;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.web.bind.annotation.PostMapping;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

class PointsReserveConsumerTest {

    @Test
    void decodesReserveSuccessWithAndWithoutUnknownFields() throws Exception {
        var method = MemberClient.class.getMethod("reservePoints", MemberPointsReserveRequest.class);
        assertThat(method.getAnnotation(PostMapping.class).value())
                .containsExactly("/api/v1/internal/member/points/reservations");

        var sample = Path.of(System.getProperty("basedir", "."), "..", "ecommerce-member",
                "src/test/resources/contracts/points-reserve-v1.json");
        try (var context = new AnnotationConfigApplicationContext(JacksonConfig.class)) {
            var mapper = context.getBean(JsonMapper.class);
            var type = mapper.constructType(method.getGenericReturnType());
            var bytes = Files.readAllBytes(sample);
            assertReservation(mapper.readValue(bytes, type));

            var extended = (ObjectNode) mapper.readTree(bytes);
            extended.put("traceId", "trace1");
            ((ObjectNode) extended.required("data")).put("remainingPoints", 80);
            assertReservation(mapper.readValue(mapper.writeValueAsBytes(extended), type));
        }
    }

    private static void assertReservation(Result<MemberPointsReserveResponse> result) {
        assertThat(result.getCode()).isEqualTo(200);
        assertThat(result.getMessage()).isEqualTo("success");
        var data = result.getData();
        assertThat(data).isNotNull();
        assertThat(data.getReservationNo()).isEqualTo("PR1");
        assertThat(data.getReservedPoints()).isEqualTo(120);
        assertThat(data.getStatus()).isEqualTo("RESERVED");
    }
}

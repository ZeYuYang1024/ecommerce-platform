package com.ecommerce.order.client;

import com.ecommerce.common.result.Result;
import com.ecommerce.order.client.dto.MemberPointsReserveRequest;
import com.ecommerce.order.client.dto.MemberPointsReserveResponse;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

class PointsReserveConsumerTest {
    @Test
    void decodesReservationUsingMemberClientReturnType() throws Exception {
        var bytes = Files.readAllBytes(Path.of(
                "../ecommerce-member/src/test/resources/contracts/points-reserve-success-v1.json"));
        var mapper = JsonMapper.builder().build();
        var sample = mapper.readTree(bytes);
        // Check wire types before Jackson can coerce strings into numbers.
        var nodes = mapper.getNodeFactory();
        assertThat(sample.path("code")).isEqualTo(nodes.numberNode(200));
        assertThat(sample.at("/data/reservedPoints")).isEqualTo(nodes.numberNode(120));
        assertThat(sample.at("/data/reservationNo")).isEqualTo(nodes.textNode("PR1"));
        assertThat(sample.at("/data/status")).isEqualTo(nodes.textNode("RESERVED"));

        var method = MemberClient.class.getMethod("reservePoints", MemberPointsReserveRequest.class);
        var type = mapper.constructType(method.getGenericReturnType());
        assertThat(type.getRawClass()).isEqualTo(Result.class);
        assertThat(type.containedType(0).getRawClass()).isEqualTo(MemberPointsReserveResponse.class);
        assertThat(Result.class.getDeclaredField("code").getType()).isEqualTo(int.class);
        var dto = MemberPointsReserveResponse.class;
        assertThat(dto.getDeclaredField("reservedPoints").getType()).isEqualTo(Integer.class);
        assertThat(dto.getDeclaredField("reservationNo").getType()).isEqualTo(String.class);
        assertThat(dto.getDeclaredField("status").getType()).isEqualTo(String.class);

        Result<MemberPointsReserveResponse> result = mapper.readValue(bytes, type);
        assertThat(result.getCode()).isEqualTo(200);
        assertThat(result.getData().getReservationNo()).isEqualTo("PR1");
        assertThat(result.getData().getReservedPoints()).isEqualTo(120);
        assertThat(result.getData().getStatus()).isEqualTo("RESERVED");
    }
}

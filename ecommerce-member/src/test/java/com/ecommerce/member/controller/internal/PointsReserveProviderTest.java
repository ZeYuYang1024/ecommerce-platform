package com.ecommerce.member.controller.internal;

import com.ecommerce.member.dto.response.internal.PointsReserveResponse;
import com.ecommerce.member.service.PointsReservationService;
import com.ecommerce.member.service.RefundCompensationService;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class PointsReserveProviderTest {
    @Test
    void returnsStableReservationFields() throws Exception {
        var service = mock(PointsReservationService.class);
        var reservation = new PointsReserveResponse();
        reservation.setReservationNo("PR1");
        reservation.setReservedPoints(120);
        reservation.setStatus("RESERVED");
        when(service.reserve(any())).thenReturn(reservation);

        var controller = new MemberInternalController(service, mock(RefundCompensationService.class));
        var response = MockMvcBuilders.standaloneSetup(controller).build()
                .perform(post("/api/v1/internal/member/points/reservations")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"userId":10001,"orderNo":"ORD-1","sceneType":"ORDER_DEDUCTION",
                                 "points":120,"idempotencyKey":"reserve:ORD-1"}
                                """))
                .andExpect(status().isOk())
                .andReturn().getResponse();

        var mapper = JsonMapper.builder().build();
        var sample = new ClassPathResource("contracts/points-reserve-success-v1.json");
        var expected = mapper.readTree(sample.getContentAsByteArray());
        var actual = mapper.readTree(response.getContentAsByteArray());
        for (String path : new String[]{"/code", "/message", "/data/reservationNo",
                "/data/reservedPoints", "/data/status"}) {
            assertThat(expected.at(path).isValueNode()).as("sample %s", path).isTrue();
            assertThat(actual.at(path)).as(path).isEqualTo(expected.at(path));
        }
    }
}

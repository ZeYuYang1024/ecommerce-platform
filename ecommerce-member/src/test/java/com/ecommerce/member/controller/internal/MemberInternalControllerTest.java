package com.ecommerce.member.controller.internal;

import com.ecommerce.common.config.JacksonConfig;
import com.ecommerce.member.dto.response.internal.PointsReserveResponse;
import com.ecommerce.member.dto.response.internal.RefundCompensationResult;
import com.ecommerce.member.service.PointsReservationService;
import com.ecommerce.member.service.RefundCompensationService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class MemberInternalControllerTest {

    @Mock
    private PointsReservationService pointsReservationService;

    @Mock
    private RefundCompensationService refundCompensationService;

    @InjectMocks
    private MemberInternalController controller;

    @Test
    void shouldReservePoints() throws Exception {
        PointsReserveResponse response = new PointsReserveResponse();
        response.setReservationNo("PR1");
        response.setReservedPoints(120);
        response.setStatus("RESERVED");
        when(pointsReservationService.reserve(any())).thenReturn(response);

        try (var context = new AnnotationConfigApplicationContext(JacksonConfig.class)) {
            var mapper = context.getBean(JsonMapper.class);
            var mockMvc = MockMvcBuilders.standaloneSetup(controller)
                    .setMessageConverters(new JacksonJsonHttpMessageConverter(mapper)).build();
            var result = mockMvc.perform(post("/api/v1/internal/member/points/reservations")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"userId":10001,"orderNo":"ORD-1","sceneType":"ORDER_DEDUCTION","points":120,"idempotencyKey":"reserve:ORD-1"}
                                    """))
                    .andExpect(status().isOk()).andReturn().getResponse();
            var sample = new ClassPathResource("contracts/points-reserve-v1.json");
            var expected = mapper.readTree(sample.getContentAsByteArray());
            var actual = mapper.readTree(result.getContentAsByteArray());
            for (var path : new String[]{"/code", "/data/reservedPoints"}) {
                assertThat(expected.at(path).isIntegralNumber()).as(path).isTrue();
                assertThat(actual.at(path).isIntegralNumber()).as(path).isTrue();
                assertThat(actual.at(path)).as(path).isEqualTo(expected.at(path));
            }
            for (var path : new String[]{"/data/reservationNo", "/data/status"}) {
                assertThat(expected.at(path).isString()).as(path).isTrue();
                assertThat(actual.at(path).isString()).as(path).isTrue();
                assertThat(actual.at(path)).as(path).isEqualTo(expected.at(path));
            }
        }
    }

    @Test
    void shouldReplayRefundCompensation() throws Exception {
        RefundCompensationResult response = new RefundCompensationResult();
        response.setDuplicate(false);
        response.setRestoredPoints(120);
        response.setReversedGrowth(199);
        when(refundCompensationService.compensate(any())).thenReturn(response);

        MockMvcBuilders.standaloneSetup(controller).build()
                .perform(post("/api/v1/internal/member/refund-compensations")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"refundNo":"RF1","orderNo":"ORD-1","userId":10001,"refundAmount":199.00,"refundType":"FULL","idempotencyKey":"refund:ORD-1:RF1"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.restoredPoints").value(120));
    }
}

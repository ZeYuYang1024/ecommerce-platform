package com.ecommerce.member.controller.internal;

import com.ecommerce.common.config.JacksonConfig;
import com.ecommerce.common.exception.GlobalExceptionHandler;
import com.ecommerce.common.result.BusinessException;
import com.ecommerce.member.common.MemberErrorCode;
import com.ecommerce.member.dto.response.internal.PointsReserveResponse;
import com.ecommerce.member.dto.request.internal.PointsReserveRequest;
import com.ecommerce.member.service.PointsReservationService;
import com.ecommerce.member.service.RefundCompensationService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import tools.jackson.databind.json.JsonMapper;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class PointsReserveProviderTest {
    @Test
    void bindsReservationWithoutCheckoutDriver() throws Exception {
        var service = mock(PointsReservationService.class);
        var controller = new MemberInternalController(service, mock(RefundCompensationService.class));
        var bytes = new ClassPathResource("contracts/points-reserve-v1.json").getContentAsByteArray();
        try (var context = new AnnotationConfigApplicationContext(JacksonConfig.class)) {
            var mapper = context.getBean(JsonMapper.class);
            var actual = mapper.readTree(bytes);
            assertThat(actual.at("/userId").isString()).as("userId must be a JSON string").isTrue();
            assertThat(actual.at("/points").isIntegralNumber()).as("points must be a JSON integer").isTrue();

            MockMvcBuilders.standaloneSetup(controller)
                    .setMessageConverters(new JacksonJsonHttpMessageConverter(mapper))
                    .build()
                    .perform(post("/api/v1/internal/member/points/reservations")
                            .contentType(MediaType.APPLICATION_JSON).content(bytes))
                    .andExpect(status().isOk());
        }

        var captured = ArgumentCaptor.forClass(PointsReserveRequest.class);
        verify(service).reserve(captured.capture());
        verifyNoMoreInteractions(service);
        var request = captured.getValue();
        assertThat(request.getUserId()).isEqualTo(9007199254740993L);
        assertThat(request.getOrderNo()).isEqualTo("ORD-42");
        assertThat(request.getSceneType()).isEqualTo("ORDER_DEDUCTION");
        assertThat(request.getPoints()).isEqualTo(350);
        assertThat(request.getIdempotencyKey()).isEqualTo("reserve:ORD-42");
    }

    @Test
    void returnsSuccessfulReservationWithoutCheckoutDriver() throws Exception {
        var service = mock(PointsReservationService.class);
        var reservation = new PointsReserveResponse();
        reservation.setReservationNo("PR-42");
        reservation.setReservedPoints(350);
        reservation.setStatus("RESERVED");
        when(service.reserve(any(PointsReserveRequest.class))).thenReturn(reservation);

        var controller = new MemberInternalController(service, mock(RefundCompensationService.class));
        var request = new ClassPathResource("contracts/points-reserve-v1.json");
        var sample = new ClassPathResource("contracts/points-reserve-success-v1.json");
        try (var context = new AnnotationConfigApplicationContext(JacksonConfig.class)) {
            var mapper = context.getBean(JsonMapper.class);
            var response = MockMvcBuilders.standaloneSetup(controller)
                    .setMessageConverters(new JacksonJsonHttpMessageConverter(mapper))
                    .build()
                    .perform(post("/api/v1/internal/member/points/reservations")
                            .contentType(MediaType.APPLICATION_JSON).content(request.getContentAsByteArray()))
                    .andExpect(status().isOk())
                    .andReturn().getResponse();
            var actual = mapper.readTree(response.getContentAsByteArray());
            assertThat(actual.at("/code").isIntegralNumber())
                    .as("code must be a JSON integer").isTrue();
            assertThat(actual.at("/data/reservedPoints").isIntegralNumber()).isTrue();
            assertThat(actual.at("/code").asInt()).isEqualTo(200);
            assertThat(actual.at("/message").asString()).isEqualTo("success");
            assertThat(actual.at("/data/reservationNo").asString()).isEqualTo("PR-42");
            assertThat(actual.at("/data/reservedPoints").asInt()).isEqualTo(350);
            assertThat(actual.at("/data/status").asString()).isEqualTo("RESERVED");
            assertThat(actual).isEqualTo(mapper.readTree(sample.getContentAsByteArray()));
        }
    }

    @Test
    void returnsInsufficientPointsFailure() throws Exception {
        var service = mock(PointsReservationService.class);
        when(service.reserve(any(PointsReserveRequest.class)))
                .thenThrow(new BusinessException(MemberErrorCode.POINTS_INSUFFICIENT));

        var controller = new MemberInternalController(service, mock(RefundCompensationService.class));
        var request = new ClassPathResource("contracts/points-reserve-v1.json");
        var sample = new ClassPathResource("contracts/points-reserve-failure-v1.json");
        try (var context = new AnnotationConfigApplicationContext(JacksonConfig.class)) {
            var mapper = context.getBean(JsonMapper.class);
            var response = MockMvcBuilders.standaloneSetup(controller)
                    .setControllerAdvice(new GlobalExceptionHandler())
                    .setMessageConverters(new JacksonJsonHttpMessageConverter(mapper))
                    .build()
                    .perform(post("/api/v1/internal/member/points/reservations")
                            .contentType(MediaType.APPLICATION_JSON).content(request.getContentAsByteArray()))
                    .andExpect(status().isOk())
                    .andReturn().getResponse();
            var actual = mapper.readTree(response.getContentAsByteArray());
            assertThat(actual.at("/code").isIntegralNumber()).isTrue();
            assertThat(actual.at("/code").asInt()).isEqualTo(10020010);
            assertThat(actual.at("/message").asString()).isEqualTo("积分不足");
            assertThat(actual.has("data")).isFalse();
            assertThat(actual).isEqualTo(mapper.readTree(sample.getContentAsByteArray()));
        }
    }
}

package com.ecommerce.member.controller.internal;

import com.ecommerce.common.config.JacksonConfig;
import com.ecommerce.member.dto.request.internal.PointsReserveRequest;
import com.ecommerce.member.dto.response.internal.PointsReserveResponse;
import com.ecommerce.member.service.PointsReservationService;
import com.ecommerce.member.service.RefundCompensationService;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class PointsReserveProviderTest {

    @Test
    void serializesReserveSuccess() throws Exception {
        var type = MemberInternalController.class;
        assertThat(type.getAnnotation(RequestMapping.class).value())
                .containsExactly("/api/v1/internal/member");
        var method = type.getMethod("reserve", PointsReserveRequest.class);
        assertThat(method.getAnnotation(PostMapping.class).value()).containsExactly("/points/reservations");

        var service = mock(PointsReservationService.class);
        var controller = new MemberInternalController(service, mock(RefundCompensationService.class));
        var request = new PointsReserveRequest(1L, "O1", "ORDER", 120, "key1");
        var response = new PointsReserveResponse();
        response.setReservationNo("PR1");
        response.setReservedPoints(120);
        response.setStatus("RESERVED");
        when(service.reserve(request)).thenReturn(response);

        try (var context = new AnnotationConfigApplicationContext(JacksonConfig.class);
             var sample = getClass().getResourceAsStream("/contracts/points-reserve-v1.json")) {
            var mapper = context.getBean(JsonMapper.class);
            var actual = mapper.writeValueAsBytes(controller.reserve(request));
            assertThat(mapper.readTree(actual)).isEqualTo(mapper.readTree(sample));
        }
    }
}

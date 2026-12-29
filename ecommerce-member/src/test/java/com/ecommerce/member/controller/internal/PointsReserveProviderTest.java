package com.ecommerce.member.controller.internal;

import com.ecommerce.common.config.JacksonConfig;
import com.ecommerce.member.dto.request.internal.PointsReserveRequest;
import com.ecommerce.member.dto.response.internal.PointsReserveResponse;
import com.ecommerce.member.service.PointsReservationService;
import com.ecommerce.member.service.RefundCompensationService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.only;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class PointsReserveProviderTest {
    @Test
    void bindsReservationAndReturnsSuccess() throws Exception {
        var service = mock(PointsReservationService.class);
        var controller = new MemberInternalController(service, mock(RefundCompensationService.class));
        var response = new PointsReserveResponse();
        response.setReservationNo("PR1");
        response.setReservedPoints(120);
        response.setStatus("RESERVED");
        when(service.reserve(any())).thenReturn(response);

        try (var context = new AnnotationConfigApplicationContext(JacksonConfig.class)) {
            var mapper = context.getBean(JsonMapper.class);
            var mvc = MockMvcBuilders.standaloneSetup(controller)
                    .setMessageConverters(new JacksonJsonHttpMessageConverter(mapper)).build();
            var result = mvc.perform(post("/api/v1/internal/member/points/reservations")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(new ClassPathResource("contracts/points-reserve-request-v1.json").getContentAsByteArray()))
                    .andExpect(status().isOk()).andReturn();

            var request = ArgumentCaptor.forClass(PointsReserveRequest.class);
            verify(service, only()).reserve(request.capture());
            assertThat(request.getValue()).isEqualTo(new PointsReserveRequest(
                    9007199254740993L, "ORD-1", "ORDER_DEDUCTION", 120, "reserve:ORD-1"));

            var actual = mapper.readTree(result.getResponse().getContentAsByteArray());
            var expected = mapper.readTree(new ClassPathResource("contracts/points-reserve-response-v1.json").getContentAsByteArray());
            assertThat(actual.get("code")).isEqualTo(expected.get("code"));
            assertThat(actual.get("message")).isEqualTo(expected.get("message"));
            assertThat(actual.get("data")).isEqualTo(expected.get("data"));
        }
    }
}

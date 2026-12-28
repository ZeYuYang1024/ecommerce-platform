package com.ecommerce.member.controller.internal;

import com.ecommerce.member.dto.request.internal.PointsReserveRequest;
import com.ecommerce.member.service.PointsReservationService;
import com.ecommerce.member.service.RefundCompensationService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class PointsReserveProviderTest {
    @Test
    void bindsReservationWithoutCheckoutDriver() throws Exception {
        var service = mock(PointsReservationService.class);
        var controller = new MemberInternalController(service, mock(RefundCompensationService.class));
        var mvc = MockMvcBuilders.standaloneSetup(controller).build();
        var sample = new ClassPathResource("contracts/points-reserve-v1.json");

        mvc.perform(post("/api/v1/internal/member/points/reservations")
                        .contentType(MediaType.APPLICATION_JSON).content(sample.getContentAsByteArray()))
                .andExpect(status().isOk());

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
}

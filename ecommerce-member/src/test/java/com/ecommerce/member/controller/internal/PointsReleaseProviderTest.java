package com.ecommerce.member.controller.internal;

import com.ecommerce.member.dto.request.internal.PointsReservationReleaseRequest;
import com.ecommerce.member.service.PointsReservationService;
import com.ecommerce.member.service.RefundCompensationService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class PointsReleaseProviderTest {
    private static final String RESERVATION_NO = "PR1901234567890123456";
    private final ClassPathResource sample = new ClassPathResource("contracts/points-release-v1.json");

    @Test
    void bindsReleaseWithoutCheckoutDriver() throws Exception {
        assertRelease(sample.getContentAsByteArray());
    }

    @Test
    void pathOverridesConflictingBodyReservationNo() throws Exception {
        var body = sample.getContentAsString(UTF_8).replace(RESERVATION_NO, "PR1901234567890123457");
        assertThat(body).contains("PR1901234567890123457");
        assertRelease(body.getBytes(UTF_8));
    }

    private void assertRelease(byte[] body) throws Exception {
        var service = mock(PointsReservationService.class);
        var controller = new MemberInternalController(service, mock(RefundCompensationService.class));
        var mvc = MockMvcBuilders.standaloneSetup(controller).build();

        mvc.perform(post("/api/v1/internal/member/points/reservations/{reservationNo}/release", RESERVATION_NO)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk());

        var captured = ArgumentCaptor.forClass(PointsReservationReleaseRequest.class);
        verify(service).release(captured.capture());
        verifyNoMoreInteractions(service);
        var request = captured.getValue();
        assertThat(request.getReservationNo()).isEqualTo(RESERVATION_NO);
        assertThat(request.getReason()).isEqualTo("ORDER_CREATE_FAILED");
        assertThat(request.getIdempotencyKey()).isEqualTo("release:20261229123000123456:ORDER_CREATE_FAILED");
    }
}

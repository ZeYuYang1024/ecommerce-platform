package com.ecommerce.member.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.ecommerce.member.checkout.ReleaseGate;
import com.ecommerce.member.dto.request.internal.PointsReservationReleaseRequest;
import com.ecommerce.member.entity.PointsReservation;
import com.ecommerce.member.mapper.MemberOrderFinanceMapper;
import com.ecommerce.member.mapper.PointsReservationMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class MemberOrderCancellationTest {
    private static final String ORDER_NO = "O-123";
    private static final String RESERVATION_NO = "R-456";

    private final ReleaseGate gate = mock(ReleaseGate.class);
    private final MemberOrderFinanceMapper finance = mock(MemberOrderFinanceMapper.class);
    private final PointsReservationMapper reservations = mock(PointsReservationMapper.class);
    private final PointsReservationService reservationService = mock(PointsReservationService.class);
    private final PointsService points = mock(PointsService.class);
    private final GrowthService growth = mock(GrowthService.class);
    private final RefundCompensationService refunds = mock(RefundCompensationService.class);
    private final MemberOrderPaymentService service = new MemberOrderPaymentService(
            finance, reservations, reservationService, points, growth, refunds);

    @BeforeAll
    static void initializeReservationMetadata() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""),
                PointsReservation.class);
    }

    @Test
    void gateRejectionStopsCancellationBeforeLocking() {
        ReflectionTestUtils.setField(service, "gate", gate);
        IllegalStateException rejection = new IllegalStateException("closed");
        doThrow(rejection).when(gate).check();

        assertSame(rejection, assertThrows(IllegalStateException.class, () -> service.cancel(ORDER_NO)));

        verify(gate).check();
        verifyNoMoreInteractions(gate);
        verifyNoInteractions(finance, reservations, reservationService, points, growth, refunds);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"CONFIRMED", "RELEASED"})
    void skipsMissingOrFinalizedReservation(String status) {
        ReflectionTestUtils.setField(service, "gate", gate);
        stubReservation(status);

        service.cancel(ORDER_NO);

        verifyLookup(true);
        verifyNoOtherCalls();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void releasesReservedPointsOnceWithOrWithoutGate(boolean gated) {
        if (gated) {
            ReflectionTestUtils.setField(service, "gate", gate);
        }
        stubReservation("RESERVED");

        service.cancel(ORDER_NO);

        verifyRelease(verifyLookup(gated));
    }

    @Test
    void propagatesReleaseFailureWithoutRetry() {
        ReflectionTestUtils.setField(service, "gate", gate);
        stubReservation("RESERVED");
        IllegalStateException failure = new IllegalStateException("release failed");
        doThrow(failure).when(reservationService).release(any());

        assertSame(failure, assertThrows(IllegalStateException.class, () -> service.cancel(ORDER_NO)));

        verifyRelease(verifyLookup(true));
    }

    private void stubReservation(String status) {
        PointsReservation reservation = null;
        if (status != null) {
            reservation = new PointsReservation();
            reservation.setOrderNo(ORDER_NO);
            reservation.setReservationNo(RESERVATION_NO);
            reservation.setStatus(status);
        }
        when(reservations.selectOne(any())).thenReturn(reservation);
    }

    private InOrder verifyLookup(boolean gated) {
        InOrder order = inOrder(gate, finance, reservations, reservationService);
        if (gated) {
            order.verify(gate).check();
        }
        order.verify(finance).lockOrder(ORDER_NO);
        ArgumentCaptor<LambdaQueryWrapper<PointsReservation>> query = ArgumentCaptor.captor();
        order.verify(reservations).selectOne(query.capture());
        LambdaQueryWrapper<PointsReservation> wrapper = query.getValue();
        String sql = wrapper.getSqlSegment();
        Map<String, Object> bindings = wrapper.getParamNameValuePairs();
        assertEquals(1, bindings.size());
        String parameter = bindings.keySet().iterator().next();
        assertEquals("(order_no = #{ew.paramNameValuePairs." + parameter + "})", sql);
        assertEquals(ORDER_NO, bindings.get(parameter));
        return order;
    }

    private void verifyRelease(InOrder order) {
        ArgumentCaptor<PointsReservationReleaseRequest> request =
                ArgumentCaptor.forClass(PointsReservationReleaseRequest.class);
        order.verify(reservationService).release(request.capture());
        assertEquals(RESERVATION_NO, request.getValue().getReservationNo());
        assertEquals("ORDER_CANCELLED", request.getValue().getReason());
        assertEquals("ORDER:O-123:RELEASE", request.getValue().getIdempotencyKey());
        verifyNoOtherCalls();
    }

    private void verifyNoOtherCalls() {
        verifyNoMoreInteractions(gate, finance, reservations, reservationService, points, growth, refunds);
    }
}

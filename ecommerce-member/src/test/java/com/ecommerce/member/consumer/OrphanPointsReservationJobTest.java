package com.ecommerce.member.consumer;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.ecommerce.common.result.Result;
import com.ecommerce.member.checkout.CheckoutDriver;
import com.ecommerce.member.client.OrderClient;
import com.ecommerce.member.entity.PointsReservation;
import com.ecommerce.member.mapper.PointsReservationMapper;
import com.ecommerce.member.service.MemberOrderPaymentService;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class OrphanPointsReservationJobTest {
    private final PointsReservationMapper reservations = mock(PointsReservationMapper.class);
    private final OrderClient orders = mock(OrderClient.class);
    private final MemberOrderPaymentService payments = mock(MemberOrderPaymentService.class);
    private final OrphanPointsReservationJob job = new OrphanPointsReservationJob(reservations, orders, payments);
    private final List<PointsReservation> first = List.of(row(3), row(17));
    private final List<PointsReservation> second = List.of(row(25), row(46), row(81));

    @BeforeAll
    static void initTable() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), "points"),
                PointsReservation.class);
    }

    @Test
    void withoutDriverOnlyBusiness404CancelsByOrderNumber() {
        when(orders.getOrderForMember("order-3")).thenThrow(new IllegalStateException("offline"));
        when(orders.getOrderForMember("order-17")).thenReturn(Result.ok());
        when(orders.getOrderForMember("order-25")).thenReturn(Result.fail(500, "error"));
        when(orders.getOrderForMember("order-46")).thenReturn(null);
        when(orders.getOrderForMember("order-81")).thenReturn(Result.fail(404, "missing"));

        scanAndCheckPages(false);

        var calls = inOrder(orders);
        for (var page : List.of(first, second)) {
            for (var row : page) calls.verify(orders).getOrderForMember(row.getOrderNo());
        }
        verify(payments).cancel("order-81");
        verifyNoMoreInteractions(orders, payments);
    }

    @Test
    void withDriverOnlyInspectsLegacyRowsAndContinuesAfterFailure() {
        var driver = mock(CheckoutDriver.class);
        ReflectionTestUtils.setField(job, "checkout", driver);
        doThrow(new IllegalStateException("offline")).when(driver).inspectLegacy(first.getFirst());

        scanAndCheckPages(true);

        var calls = inOrder(driver);
        for (var page : List.of(first, second)) {
            for (var row : page) calls.verify(driver).inspectLegacy(row);
        }
        verifyNoMoreInteractions(driver);
        verifyNoInteractions(orders, payments);
    }

    private void scanAndCheckPages(boolean withDriver) {
        var pages = List.of(first, second, List.<PointsReservation>of());
        var queries = new ArrayList<LambdaQueryWrapper<PointsReservation>>();
        when(reservations.selectList(any())).thenAnswer(call -> {
            assertThat(queries).hasSizeLessThan(pages.size());
            queries.add(call.getArgument(0));
            return pages.get(queries.size() - 1);
        });

        var start = LocalDateTime.now();
        job.releaseOrphanReservations();
        var end = LocalDateTime.now();

        assertThat(queries).hasSize(3);
        var cursors = List.of(0L, first.getLast().getId(), second.getLast().getId());
        String legacy = withDriver ? "checkout_key IS NULL AND " : "";
        var pattern = Pattern.compile("\\(" + legacy + "id > " + parameter("cursor")
                + " AND status = " + parameter("status") + " AND expired_at <= " + parameter("expiry")
                + "\\) ORDER BY id ASC LIMIT 100");
        LocalDateTime cutoff = null;
        for (int i = 0; i < queries.size(); i++) {
            var query = queries.get(i);
            String sql = query.getSqlSegment().replaceAll("\\s+", " ").trim();
            var matcher = pattern.matcher(sql);
            assertThat(matcher.matches()).as("page %s SQL %s", i + 1, sql).isTrue();
            var params = query.getParamNameValuePairs();
            assertThat(params.get(matcher.group("cursor"))).isEqualTo(cursors.get(i));
            assertThat(params.get(matcher.group("status"))).isEqualTo("RESERVED");
            var expiry = (LocalDateTime) params.get(matcher.group("expiry"));
            if (i == 0) cutoff = expiry;
            assertThat(expiry).isBetween(start, end).isEqualTo(cutoff);
        }
    }

    private static String parameter(String name) {
        return "#\\{ew\\.paramNameValuePairs\\.(?<" + name + ">\\w+)}";
    }

    private static PointsReservation row(long id) {
        var row = new PointsReservation();
        row.setId(id);
        row.setOrderNo("order-" + id);
        row.setReservationNo("reservation-" + id);
        return row;
    }
}

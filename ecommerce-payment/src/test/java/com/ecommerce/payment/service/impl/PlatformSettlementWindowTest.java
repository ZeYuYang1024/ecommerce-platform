package com.ecommerce.payment.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.ecommerce.payment.client.OrderClient;
import com.ecommerce.payment.entity.DailySettlement;
import com.ecommerce.payment.entity.Payment;
import com.ecommerce.payment.entity.Refund;
import com.ecommerce.payment.mapper.DailySettlementMapper;
import com.ecommerce.payment.mapper.PaymentMapper;
import com.ecommerce.payment.mapper.RefundMapper;
import com.ecommerce.payment.mapper.SettlementAdjustmentMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PlatformSettlementWindowTest {
    private static final Pattern PARAM = Pattern.compile("#\\{ew\\.paramNameValuePairs\\.(\\w+)}");

    @Mock private DailySettlementMapper settlementMapper;
    @Mock private PaymentMapper paymentMapper;
    @Mock private RefundMapper refundMapper;
    @Mock private OrderClient orderClient;
    @Mock private SettlementAdjustmentMapper adjustmentMapper;
    @InjectMocks private SettlementServiceImpl service;
    @Captor private ArgumentCaptor<LambdaQueryWrapper<Payment>> payments;
    @Captor private ArgumentCaptor<LambdaQueryWrapper<Refund>> refunds;

    @Test
    void settlementUsesHalfOpenDayAndFallsBackToCreationOnlyForMissingPaymentTime() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), Payment.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), Refund.class);
        LocalDate day = LocalDate.of(2024, 2, 29);
        var start = day.atStartOfDay();
        var end = day.plusDays(1).atStartOfDay();
        DailySettlement draft = new DailySettlement();
        draft.setSettlementDate(day);
        draft.setStatus(0);
        when(settlementMapper.selectOne(any())).thenReturn(draft);

        service.generateSettlement(day.toString());

        verify(paymentMapper).selectList(payments.capture());
        assertQuery(payments.getValue(),
                "(status IN (?,?) AND ((paid_at >= ? AND paid_at < ?) OR "
                        + "(paid_at IS NULL AND created_at >= ? AND created_at < ?)))",
                1, 3, start, end, start, end);

        verify(refundMapper).selectList(refunds.capture());
        assertQuery(refunds.getValue(),
                "(created_at >= ? AND created_at < ? AND status = ?)", start, end, 1);
    }

    private static void assertQuery(LambdaQueryWrapper<?> query, String expectedSql, Object... expectedValues) {
        List<Object> values = new ArrayList<>();
        String sql = PARAM.matcher(query.getSqlSegment()).replaceAll(match -> {
            values.add(query.getParamNameValuePairs().get(match.group(1)));
            return "?";
        });
        assertThat(sql.replaceAll("\\s+", " ").trim()).isEqualTo(expectedSql);
        assertThat(values).containsExactly(expectedValues);
    }
}

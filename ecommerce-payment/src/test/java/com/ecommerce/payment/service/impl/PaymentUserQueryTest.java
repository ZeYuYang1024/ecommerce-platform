package com.ecommerce.payment.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.ecommerce.common.result.BusinessException;
import com.ecommerce.payment.common.PaymentErrorCode;
import com.ecommerce.payment.dto.response.PaymentVO;
import com.ecommerce.payment.entity.Payment;
import com.ecommerce.payment.mapper.PaymentMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PaymentUserQueryTest {
    private static final Pattern EQUALITY = Pattern.compile(
            "(\\w+)\\s*=\\s*#\\{ew\\.paramNameValuePairs\\.(\\w+)\\}");

    @Mock
    private PaymentMapper paymentMapper;

    @InjectMocks
    private PaymentServiceImpl service;

    @Captor
    private ArgumentCaptor<LambdaQueryWrapper<Payment>> query;

    @BeforeAll
    static void initPaymentMetadata() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), Payment.class);
    }

    @Test
    void returnsPaymentForMatchingBuyerAndOrder() {
        Long userId = 37L;
        String orderNo = "202605091200000037";
        Payment payment = new Payment();
        payment.setPaymentNo("PAY-123");
        payment.setUserId(userId);
        payment.setOrderNo(orderNo);
        payment.setStatus(1);
        when(paymentMapper.selectOne(any())).thenReturn(payment);

        PaymentVO result = service.queryByOrderNoForUser(userId, orderNo);

        assertBuyerAndOrderQuery(userId, orderNo);
        assertThat(result.getPaymentNo()).isEqualTo(payment.getPaymentNo());
        assertThat(result.getUserId()).isEqualTo(userId);
        assertThat(result.getOrderNo()).isEqualTo(orderNo);
    }

    @Test
    void reportsPaymentNotFoundWhenBuyerAndOrderDoNotMatch() {
        Long userId = 82L;
        String orderNo = "202605101300000091";
        when(paymentMapper.selectOne(any())).thenReturn(null);

        assertThatThrownBy(() -> service.queryByOrderNoForUser(userId, orderNo))
                .isInstanceOfSatisfying(BusinessException.class, error ->
                        assertThat(error.getErrorCode().getCode()).isEqualTo(PaymentErrorCode.PAYMENT_NOT_FOUND.getCode()));
        assertBuyerAndOrderQuery(userId, orderNo);
    }

    private void assertBuyerAndOrderQuery(Long userId, String orderNo) {
        verify(paymentMapper).selectOne(query.capture());
        LambdaQueryWrapper<Payment> wrapper = query.getValue();
        // Rendering the SQL populates the wrapper's parameter map lazily.
        String sql = wrapper.getSqlSegment();
        String[] predicates = sql.replaceAll("[()]", "").trim().split("(?i)\\s+AND\\s+");
        assertThat(predicates).as("WHERE %s", sql).hasSize(2);
        Map<String, Object> bindings = new HashMap<>();
        for (String predicate : predicates) {
            Matcher matcher = EQUALITY.matcher(predicate);
            assertThat(matcher.matches()).as("Expected equality in %s", predicate).isTrue();
            bindings.put(matcher.group(1), wrapper.getParamNameValuePairs().get(matcher.group(2)));
        }
        assertThat(bindings).containsExactlyInAnyOrderEntriesOf(Map.of("user_id", userId, "order_no", orderNo));
    }
}

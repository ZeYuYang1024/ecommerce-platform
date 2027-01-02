package com.ecommerce.coupon.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.AbstractWrapper;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.ecommerce.common.result.BusinessException;
import com.ecommerce.coupon.common.CouponErrorCode;
import com.ecommerce.coupon.entity.CouponTemplate;
import com.ecommerce.coupon.entity.UserCoupon;
import com.ecommerce.coupon.mapper.CouponTemplateMapper;
import com.ecommerce.coupon.mapper.UserCouponMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class CouponClaimTest {
    private static final long USER_ID = 17L;
    private static final long TEMPLATE_ID = 31L;

    @Mock private CouponTemplateMapper templates;
    @Mock private UserCouponMapper coupons;
    @InjectMocks private CouponServiceImpl service;
    @Captor private ArgumentCaptor<LambdaUpdateWrapper<CouponTemplate>> update;
    @Captor private ArgumentCaptor<UserCoupon> inserted;

    @BeforeAll
    static void initializeLambdaColumns() {
        var assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "claim");
        TableInfoHelper.initTableInfo(assistant, CouponTemplate.class);
        TableInfoHelper.initTableInfo(assistant, UserCoupon.class);
    }

    @Test
    void rejectsFullyIssuedTemplateEvenWithRemainingStock() {
        givenTemplate(10, 1);
        assertRejected(CouponErrorCode.COUPON_EXHAUSTED);
        verify(coupons).selectCount(any());
        verify(templates, never()).update(any(), any());
    }

    @Test
    void rejectsEmptyStockEvenBelowTotalLimit() {
        givenTemplate(9, 0);
        assertRejected(CouponErrorCode.COUPON_EXHAUSTED);
        verify(coupons).selectCount(any());
        verify(templates, never()).update(any(), any());
    }

    @Test
    void rejectsUserAtPersonalLimit() {
        givenTemplate(9, 1);
        givenUserCount(2);
        assertRejected(CouponErrorCode.USER_LIMIT_REACHED);
        verify(templates, never()).update(any(), any());
    }

    @Test
    void rejectsClaimWhenConditionalDecrementAffectsNoRows() {
        givenTemplate(9, 1);
        givenUserCount(1);
        when(templates.update(isNull(), any())).thenReturn(0);

        assertRejected(CouponErrorCode.COUPON_EXHAUSTED);
        verifyDecrement();
    }

    @Test
    void decrementsBeforeIssuingOneUnusedCoupon() {
        givenTemplate(9, 1);
        givenUserCount(1);
        when(templates.update(isNull(), any())).thenReturn(1);

        service.claim(USER_ID, TEMPLATE_ID);

        verifyDecrement();
        verify(coupons).insert(inserted.capture());
        var order = inOrder(templates, coupons);
        order.verify(templates).update(isNull(), any());
        order.verify(coupons).insert(any(UserCoupon.class));
        assertThat(inserted.getValue().getUserId()).isEqualTo(USER_ID);
        assertThat(inserted.getValue().getTemplateId()).isEqualTo(TEMPLATE_ID);
        assertThat(inserted.getValue().getStatus()).isZero();
    }

    private void givenTemplate(long issued, int remaining) {
        var template = new CouponTemplate();
        template.setId(TEMPLATE_ID);
        template.setStatus(1);
        template.setTotalCount(10);
        template.setRemainingCount(remaining);
        template.setPerUserLimit(2);
        template.setStartTime(LocalDateTime.now().minusDays(1));
        template.setEndTime(LocalDateTime.now().plusDays(1));
        when(templates.selectOne(any())).thenReturn(template);
        doReturn(issued).when(coupons).selectCount(argThat(query ->
                condition(query).equals("(template_id = " + TEMPLATE_ID + ")")));
    }

    private void givenUserCount(long count) {
        String user = "user_id = " + USER_ID;
        String template = "template_id = " + TEMPLATE_ID;
        doReturn(count).when(coupons).selectCount(argThat(query -> {
            String sql = condition(query);
            return sql.equals("(" + user + " AND " + template + ")")
                    || sql.equals("(" + template + " AND " + user + ")");
        }));
    }

    private void assertRejected(CouponErrorCode expected) {
        var error = assertThrows(BusinessException.class, () -> service.claim(USER_ID, TEMPLATE_ID));
        assertThat(error.getErrorCode().getCode()).isEqualTo(expected.getCode());
        verify(coupons, never()).insert(any(UserCoupon.class));
    }

    private void verifyDecrement() {
        verify(templates).update(isNull(), update.capture());
        var wrapper = update.getValue();
        assertThat(condition(wrapper)).isIn(
                "(id = " + TEMPLATE_ID + " AND remaining_count > 0)",
                "(remaining_count > 0 AND id = " + TEMPLATE_ID + ")");
        assertThat(wrapper.getSqlSet()).isEqualToNormalizingWhitespace("remaining_count = remaining_count - 1");
    }

    // Render first so MyBatis-Plus populates the parameter map before resolving each column's value.
    private static String condition(Wrapper<?> wrapper) {
        String sql = wrapper.getSqlSegment();
        var bindings = ((AbstractWrapper<?, ?, ?>) wrapper).getParamNameValuePairs();
        for (var entry : bindings.entrySet()) {
            sql = sql.replace("#{ew.paramNameValuePairs." + entry.getKey() + "}", entry.getValue().toString());
        }
        return sql;
    }
}

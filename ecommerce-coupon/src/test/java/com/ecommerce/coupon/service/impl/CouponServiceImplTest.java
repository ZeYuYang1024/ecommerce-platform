package com.ecommerce.coupon.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ecommerce.coupon.common.CouponErrorCode;
import com.ecommerce.coupon.dto.response.CouponVO;
import com.ecommerce.common.result.BusinessException;
import com.ecommerce.coupon.entity.CouponTemplate;
import com.ecommerce.coupon.entity.UserCoupon;
import com.ecommerce.coupon.mapper.CouponTemplateMapper;
import com.ecommerce.coupon.mapper.UserCouponMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import static org.mockito.Mockito.times;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;

@ExtendWith(MockitoExtension.class)
class CouponServiceImplTest {

    @Mock
    private CouponTemplateMapper templateMapper;

    @Mock
    private UserCouponMapper userCouponMapper;

    @Mock
    private org.springframework.jdbc.core.JdbcTemplate db;

    @InjectMocks
    private CouponServiceImpl couponService;

    @org.junit.jupiter.api.BeforeEach
    void unguardedSchema() {
        org.mockito.Mockito.lenient().when(db.queryForObject(any(String.class),
                org.mockito.ArgumentMatchers.eq(Integer.class))).thenReturn(0);
    }

    @Captor
    private ArgumentCaptor<Page<CouponTemplate>> pageCaptor;

    @Captor
    private ArgumentCaptor<LambdaQueryWrapper<CouponTemplate>> queryCaptor;

    @BeforeAll
    static void initTemplateMetadata() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), CouponTemplate.class);
    }

    @ParameterizedTest
    @CsvSource({
            ", , ''",
            ", 0, '(status = 0)'",
            "2001, , '(merchant_id = 2001)'",
            "2001, 0, '(merchant_id = 2001 AND status = 0)'"
    })
    void listTemplates_shouldPreserveScopeAndStablePagination(Long merchantId, Integer status, String filters) {
        Page<CouponTemplate> result = new Page<>();
        when(templateMapper.selectPage(any(), any())).thenReturn(result);

        Page<CouponTemplate> actual = merchantId == null
                ? couponService.listTemplates(status, 3, 17)
                : couponService.listTemplates(status, 3, 17, merchantId);

        assertThat(actual).isSameAs(result);
        verify(templateMapper).selectPage(pageCaptor.capture(), queryCaptor.capture());
        assertThat(pageCaptor.getValue().getCurrent()).isEqualTo(3);
        assertThat(pageCaptor.getValue().getSize()).isEqualTo(17);
        LambdaQueryWrapper<CouponTemplate> query = queryCaptor.getValue();
        String sql = query.getSqlSegment();
        for (var parameter : query.getParamNameValuePairs().entrySet()) {
            sql = sql.replace("#{ew.paramNameValuePairs." + parameter.getKey() + "}", parameter.getValue().toString());
        }
        assertThat(sql.trim().replaceAll(",\\s*", ", "))
                .isEqualTo((filters + " ORDER BY created_at DESC, id DESC").trim());
    }

    @Test
    void listTemplates_shouldRejectMissingMerchantBeforeQuery() {
        assertThatThrownBy(() -> couponService.listTemplates(0, 3, 17, null))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isSameAs(CouponErrorCode.COUPON_FORBIDDEN));
        verifyNoInteractions(templateMapper, userCouponMapper, db);
    }

    @Test
    void use_shouldMarkCouponWithConditionalAtomicUpdate() {
        UserCoupon coupon = new UserCoupon();
        coupon.setId(11L);
        coupon.setTemplateId(21L);
        coupon.setStatus(0);
        CouponTemplate template = new CouponTemplate();
        template.setId(21L);
        template.setStatus(1);
        when(userCouponMapper.selectById(11L)).thenReturn(coupon);
        when(templateMapper.selectById(21L)).thenReturn(template);
        when(userCouponMapper.markUsedIfAvailable(11L, "order-1")).thenReturn(1);

        couponService.use(11L, "order-1");

        verify(userCouponMapper).markUsedIfAvailable(11L, "order-1");
    }

    @Test
    void use_shouldAllowSameOrderWhenRereadShowsUsed() {
        stubMissedCouponUpdate(couponSnapshot(1, "order-1"));

        couponService.use(11L, "order-1");

        verifyMissedCouponUpdate();
    }

    @Test
    void use_shouldRejectOtherOrderWhenRereadShowsUsed() {
        assertMissedCouponUpdateRejected(couponSnapshot(1, "order-2"));
    }

    @Test
    void use_shouldRejectSameOrderWhenRereadShowsUnused() {
        assertMissedCouponUpdateRejected(couponSnapshot(0, "order-1"));
    }

    @Test
    void use_shouldRejectMissingCouponOnReread() {
        assertMissedCouponUpdateRejected(null);
    }

    private void assertMissedCouponUpdateRejected(UserCoupon current) {
        stubMissedCouponUpdate(current);

        assertThatThrownBy(() -> couponService.use(11L, "order-1"))
                .isInstanceOfSatisfying(BusinessException.class, error ->
                        assertThat(error.getErrorCode()).isEqualTo(CouponErrorCode.COUPON_ALREADY_USED));

        verifyMissedCouponUpdate();
    }

    private UserCoupon couponSnapshot(int status, String orderNo) {
        UserCoupon coupon = new UserCoupon();
        coupon.setId(11L);
        coupon.setTemplateId(21L);
        coupon.setStatus(status);
        coupon.setOrderNo(orderNo);
        return coupon;
    }

    private void stubMissedCouponUpdate(UserCoupon current) {
        CouponTemplate template = new CouponTemplate();
        template.setId(21L);
        template.setStatus(1);
        when(userCouponMapper.selectById(11L)).thenReturn(couponSnapshot(0, null), current);
        when(templateMapper.selectById(21L)).thenReturn(template);
        when(userCouponMapper.markUsedIfAvailable(11L, "order-1")).thenReturn(0);
    }

    private void verifyMissedCouponUpdate() {
        var order = inOrder(userCouponMapper, templateMapper);
        order.verify(userCouponMapper).selectById(11L);
        order.verify(templateMapper).selectById(21L);
        order.verify(userCouponMapper).markUsedIfAvailable(11L, "order-1");
        order.verify(userCouponMapper).selectById(11L);
        verify(userCouponMapper, times(2)).selectById(11L);
        verify(userCouponMapper).markUsedIfAvailable(11L, "order-1");
        verifyNoMoreInteractions(userCouponMapper, templateMapper);
    }

    @Test
    void use_shouldAllowRetryForSameOrder() {
        UserCoupon coupon = new UserCoupon();
        coupon.setId(11L);
        coupon.setStatus(1);
        coupon.setOrderNo("order-1");
        when(userCouponMapper.selectById(11L)).thenReturn(coupon);

        couponService.use(11L, "order-1");

        verify(userCouponMapper, never()).markUsedIfAvailable(any(), any());
        verifyNoInteractions(templateMapper);
    }

    @Test
    void use_shouldRejectCouponAlreadyUsedByAnotherOrder() {
        UserCoupon coupon = new UserCoupon();
        coupon.setId(11L);
        coupon.setStatus(1);
        coupon.setOrderNo("order-1");
        when(userCouponMapper.selectById(11L)).thenReturn(coupon);

        assertThatThrownBy(() -> couponService.use(11L, "order-2"))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    void updateTemplate_shouldRejectCrossTenantMerchantUpdate() {
        CouponTemplate existing = new CouponTemplate();
        existing.setId(1001L);
        existing.setMerchantId(3002L);
        existing.setName("foreign-template");
        when(templateMapper.selectOne(any())).thenReturn(existing);

        CouponTemplate incoming = new CouponTemplate();
        incoming.setId(1001L);
        incoming.setName("hack-template");

        assertThatThrownBy(() -> couponService.updateTemplate(incoming, 2001L))
                .isInstanceOf(BusinessException.class);

        verify(templateMapper, never()).updateById(any(CouponTemplate.class));
    }

    @Test
    void updateTemplate_shouldRejectMerchantTotalBelowIssuedCount() {
        CouponTemplate edit = merchantEditWithThreeIssued(2);

        assertThatThrownBy(() -> couponService.updateTemplate(edit, 2001L))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getErrorCode()).isSameAs(CouponErrorCode.COUPON_TOTAL_BELOW_ISSUED));

        verify(templateMapper, never()).updateById(org.mockito.ArgumentMatchers.<CouponTemplate>any());
    }

    @ParameterizedTest
    @CsvSource({"3, 3, 0", ", 10, 7"})
    void updateTemplate_shouldPreserveMerchantAndRecomputeRemaining(
            Integer requestedTotal, int expectedTotal, int expectedRemaining) {
        CouponTemplate edit = merchantEditWithThreeIssued(requestedTotal);
        when(templateMapper.updateById(org.mockito.ArgumentMatchers.<CouponTemplate>any())).thenAnswer(invocation -> {
            assertMerchantTemplate(invocation.getArgument(0), expectedTotal, expectedRemaining);
            return 1;
        });

        CouponTemplate result = couponService.updateTemplate(edit, 2001L);

        verify(templateMapper).updateById(org.mockito.ArgumentMatchers.<CouponTemplate>any());
        assertMerchantTemplate(result, expectedTotal, expectedRemaining);
    }

    private CouponTemplate merchantEditWithThreeIssued(Integer requestedTotal) {
        CouponTemplate existing = new CouponTemplate();
        existing.setId(1001L);
        existing.setMerchantId(2001L);
        existing.setType("FLAT");
        existing.setDiscountAmount(new BigDecimal("5.00"));
        existing.setTotalCount(10);
        existing.setRemainingCount(4);
        when(templateMapper.selectOne(any())).thenReturn(existing);
        when(userCouponMapper.selectCount(any())).thenReturn(3L);

        CouponTemplate edit = new CouponTemplate();
        edit.setId(1001L);
        edit.setMerchantId(3002L);
        edit.setTotalCount(requestedTotal);
        edit.setRemainingCount(100);
        return edit;
    }

    private static void assertMerchantTemplate(CouponTemplate template, int total, int remaining) {
        assertThat(template.getId()).isEqualTo(1001L);
        assertThat(template.getMerchantId()).isEqualTo(2001L);
        assertThat(template.getTotalCount()).isEqualTo(total);
        assertThat(template.getRemainingCount()).isEqualTo(remaining);
    }

    @Test
    void issuanceIgnoresClientRemainingCountAndPreservesIssuedQuantityOnUpdate() {
        CouponTemplate template = new CouponTemplate();
        template.setType("FLAT");
        template.setDiscountAmount(new BigDecimal("5.00"));
        template.setId(1001L);
        template.setTotalCount(10);
        template.setRemainingCount(100);
        assertThat(couponService.createTemplate(template).getRemainingCount()).isEqualTo(10);

        when(templateMapper.selectOne(any())).thenReturn(template);
        when(userCouponMapper.selectCount(any())).thenReturn(3L);
        CouponTemplate edit = new CouponTemplate();
        edit.setId(1001L);
        edit.setTotalCount(5);
        edit.setRemainingCount(100);
        assertThat(couponService.updateTemplate(edit).getRemainingCount()).isEqualTo(2);
    }

    @Test
    void createTemplate_shouldRejectDiscountRateAboveOne() {
        CouponTemplate template = new CouponTemplate();
        template.setType("DISCOUNT");
        template.setDiscountRate(new BigDecimal("1.01"));
        template.setTotalCount(10);

        assertThatThrownBy(() -> couponService.createTemplate(template))
                .isInstanceOf(BusinessException.class);
        verify(templateMapper, never()).insert(any(CouponTemplate.class));
    }

    @Test
    void verify_shouldCapFlatDiscountAtOrderAmount() {
        UserCoupon userCoupon = new UserCoupon();
        userCoupon.setId(11L);
        userCoupon.setUserId(22L);
        userCoupon.setTemplateId(33L);
        userCoupon.setStatus(0);
        CouponTemplate template = new CouponTemplate();
        template.setId(33L);
        template.setName("Large flat discount");
        template.setType("FLAT");
        template.setDiscountAmount(new BigDecimal("50.00"));
        template.setStatus(1);
        when(userCouponMapper.selectById(11L)).thenReturn(userCoupon);
        when(templateMapper.selectById(33L)).thenReturn(template);

        var result = couponService.verify(11L, 22L, new BigDecimal("12.00"), Map.of(77L, new BigDecimal("5.00")));

        assertThat(result.isValid()).isTrue();
        assertThat(result.getDiscount()).isEqualByComparingTo("12.00");
    }

    @Test
    void verify_shouldScopeMerchantThresholdRateAndCapToOwnedItems() {
        UserCoupon coupon = new UserCoupon();
        coupon.setUserId(22L);
        coupon.setTemplateId(33L);
        coupon.setStatus(0);
        CouponTemplate template = new CouponTemplate();
        template.setMerchantId(71L);
        template.setType("DISCOUNT");
        template.setMinAmount(new BigDecimal("20.00"));
        template.setDiscountRate(new BigDecimal("0.80"));
        template.setStatus(1);
        when(userCouponMapper.selectById(11L)).thenReturn(coupon);
        when(templateMapper.selectById(33L)).thenReturn(template);

        BigDecimal orderAmount = new BigDecimal("100.00");
        assertThatThrownBy(() -> couponService.verify(11L, 22L, orderAmount, Map.of(72L, orderAmount)))
                .isInstanceOfSatisfying(BusinessException.class, error ->
                        assertThat(error.getErrorCode()).isEqualTo(CouponErrorCode.COUPON_MERCHANT_NOT_IN_ORDER));
        assertThatThrownBy(() -> couponService.verify(11L, 22L, orderAmount, Map.of(71L, new BigDecimal("19.99"))))
                .isInstanceOfSatisfying(BusinessException.class, error ->
                        assertThat(error.getErrorCode()).isEqualTo(CouponErrorCode.MIN_AMOUNT_NOT_MET));

        Map<Long, BigDecimal> subtotals = Map.of(71L, new BigDecimal("25.00"), 72L, new BigDecimal("75.00"));
        assertThat(couponService.verify(11L, 22L, orderAmount, subtotals).getDiscount()).isEqualByComparingTo("5.00");
        template.setType("FULL_REDUCTION");
        template.setDiscountAmount(new BigDecimal("30.00"));
        assertThat(couponService.verify(11L, 22L, orderAmount, subtotals).getDiscount()).isEqualByComparingTo("25.00");
    }

    @Test
    void getTemplateById_shouldReturnTemplateAndRejectMissingTemplate() {
        CouponTemplate template = new CouponTemplate();
        template.setId(41L);
        when(templateMapper.selectById(41L)).thenReturn(template);

        assertThat(couponService.getTemplateById(41L)).isSameAs(template);
        assertThatThrownBy(() -> couponService.getTemplateById(42L))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    void release_shouldOnlyRequestConditionalReleaseForMatchingOrder() {
        couponService.release(11L, "order-1");

        verify(userCouponMapper).releaseForOrder(11L, "order-1");
        couponService.release(null, "order-1");
        couponService.release(11L, " ");
        verify(userCouponMapper, times(1)).releaseForOrder(any(), any());
    }

    @Test
    void listCurrentUserCouponSummaries_shouldReturnCompactCouponsForCurrentUser() {
        UserCoupon first = new UserCoupon();
        first.setId(7001L);
        first.setUserId(2001L);
        first.setTemplateId(3001L);
        first.setStatus(0);

        UserCoupon second = new UserCoupon();
        second.setId(7002L);
        second.setUserId(2001L);
        second.setTemplateId(3001L);
        second.setStatus(1);

        CouponTemplate template = new CouponTemplate();
        template.setId(3001L);
        template.setMerchantId(42L);
        template.setName("618 coupon");
        template.setType("FLAT");
        template.setMinAmount(new BigDecimal("100.00"));
        template.setDiscountAmount(new BigDecimal("10.00"));
        template.setStatus(1);
        template.setStartTime(LocalDateTime.now().minusDays(1));
        template.setEndTime(LocalDateTime.now().minusMinutes(1));

        when(userCouponMapper.selectList(any())).thenReturn(List.of(first, second));
        when(templateMapper.selectById(3001L)).thenReturn(template);

        List<CouponVO> result = invokeCurrentUserCouponSummaries(2001L);

        assertThat(result)
                .hasSize(2)
                .extracting(CouponVO::getUserCouponId, CouponVO::getId, CouponVO::getName, CouponVO::getStatus, CouponVO::getMerchantId)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(7001L, 3001L, "618 coupon", 2, 42L),
                        org.assertj.core.groups.Tuple.tuple(7002L, 3001L, "618 coupon", 1, 42L)
                );
        verify(templateMapper).selectById(3001L);
    }

    @SuppressWarnings("unchecked")
    private List<CouponVO> invokeCurrentUserCouponSummaries(Long userId) {
        try {
            Method method = CouponServiceImpl.class.getMethod("listCurrentUserCouponSummaries", Long.class);
            return (List<CouponVO>) method.invoke(couponService, userId);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError("Expected summary-oriented current-user coupon read path", e);
        }
    }
}

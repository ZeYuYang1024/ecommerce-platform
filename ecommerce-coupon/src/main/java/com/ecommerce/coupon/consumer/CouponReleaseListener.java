package com.ecommerce.coupon.consumer;

import com.ecommerce.common.dto.CouponReleaseMessage;
import com.ecommerce.coupon.service.CouponService;
import org.springframework.beans.factory.ObjectProvider;
import com.ecommerce.coupon.checkout.LegacyCoupons;
import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.apache.rocketmq.spring.core.RocketMQListener;
import org.springframework.stereotype.Component;

@Component
@RocketMQMessageListener(topic = CouponReleaseMessage.TOPIC,
        consumerGroup = "${spring.application.name}-release")
public class CouponReleaseListener implements RocketMQListener<CouponReleaseMessage> {

    private final CouponService couponService;

    private final ObjectProvider<LegacyCoupons> guarded;

    public CouponReleaseListener(CouponService couponService, ObjectProvider<LegacyCoupons> guarded) {
        this.guarded = guarded;
        this.couponService = couponService;
    }

    @Override
    public void onMessage(CouponReleaseMessage message) {
        LegacyCoupons legacy = guarded.getIfAvailable();
        if (legacy != null) legacy.enqueue(message.getOrderNo(), message.getUserCouponId());
        else couponService.release(message.getUserCouponId(), message.getOrderNo());
    }
}

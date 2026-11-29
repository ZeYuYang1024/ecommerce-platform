package com.ecommerce.coupon.consumer;

import com.ecommerce.common.dto.CouponReleaseMessage;
import com.ecommerce.coupon.service.CouponService;
import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.apache.rocketmq.spring.core.RocketMQListener;
import org.springframework.stereotype.Component;

@Component
@RocketMQMessageListener(topic = CouponReleaseMessage.TOPIC,
        consumerGroup = "${spring.application.name}-release")
public class CouponReleaseListener implements RocketMQListener<CouponReleaseMessage> {

    private final CouponService couponService;

    public CouponReleaseListener(CouponService couponService) {
        this.couponService = couponService;
    }

    @Override
    public void onMessage(CouponReleaseMessage message) {
        couponService.release(message.getUserCouponId(), message.getOrderNo());
    }
}

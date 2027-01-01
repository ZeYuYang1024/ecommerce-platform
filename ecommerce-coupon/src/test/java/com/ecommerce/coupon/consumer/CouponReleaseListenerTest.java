package com.ecommerce.coupon.consumer;

import com.ecommerce.common.dto.CouponReleaseMessage;
import com.ecommerce.coupon.checkout.LegacyCoupons;
import com.ecommerce.coupon.service.CouponService;
import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class CouponReleaseListenerTest {

    @Mock
    private CouponService couponService;
    @Mock
    private ObjectProvider<LegacyCoupons> guarded;
    @Mock
    private LegacyCoupons legacy;

    private final CouponReleaseMessage message = new CouponReleaseMessage(731L, "ORD-42");
    private CouponReleaseListener listener;

    @BeforeEach
    void setUp() {
        listener = new CouponReleaseListener(couponService, guarded);
    }

    @Test
    void subscribesToCouponReleaseWithApplicationConsumerGroup() {
        RocketMQMessageListener subscription =
                CouponReleaseListener.class.getAnnotation(RocketMQMessageListener.class);

        assertNotNull(subscription);
        assertEquals("coupon-release", subscription.topic());
        assertEquals("${spring.application.name}-release", subscription.consumerGroup());
        assertEquals("coupon-release", CouponReleaseMessage.TOPIC);
    }

    @Test
    void enqueuesWhenGuardIsAvailable() {
        when(guarded.getIfAvailable()).thenReturn(legacy);

        listener.onMessage(message);

        verifyOnlyEnqueued();
    }

    @Test
    void releasesDirectlyWhenGuardIsAbsent() {
        when(guarded.getIfAvailable()).thenReturn(null);

        listener.onMessage(message);

        verifyOnlyReleasedDirectly();
    }

    @Test
    void propagatesEnqueueFailureWithoutDirectRelease() {
        when(guarded.getIfAvailable()).thenReturn(legacy);
        IllegalStateException failure = new IllegalStateException("enqueue failed");
        doThrow(failure).when(legacy).enqueue("ORD-42", 731L);

        assertSame(failure, assertThrows(IllegalStateException.class, () -> listener.onMessage(message)));
        verifyOnlyEnqueued();
    }

    @Test
    void propagatesDirectReleaseFailureWithoutRetry() {
        when(guarded.getIfAvailable()).thenReturn(null);
        IllegalStateException failure = new IllegalStateException("release failed");
        doThrow(failure).when(couponService).release(731L, "ORD-42");

        assertSame(failure, assertThrows(IllegalStateException.class, () -> listener.onMessage(message)));
        verifyOnlyReleasedDirectly();
    }

    private void verifyOnlyEnqueued() {
        verify(legacy).enqueue("ORD-42", 731L);
        verifyNoMoreInteractions(legacy);
        verifyNoInteractions(couponService);
    }

    private void verifyOnlyReleasedDirectly() {
        verify(couponService).release(731L, "ORD-42");
        verifyNoMoreInteractions(couponService);
        verifyNoInteractions(legacy);
    }
}

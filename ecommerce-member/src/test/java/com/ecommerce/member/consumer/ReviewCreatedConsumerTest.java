package com.ecommerce.member.consumer;

import com.ecommerce.common.dto.ReviewCreatedMessage;
import com.ecommerce.member.service.PointsService;
import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ReviewCreatedConsumerTest {
    private final PointsService points = mock(PointsService.class);
    private final ReviewCreatedConsumer consumer = new ReviewCreatedConsumer(points);

    @Test
    void listensOnReviewCreatedTopicWithMemberGroup() {
        RocketMQMessageListener listener = ReviewCreatedConsumer.class.getAnnotation(RocketMQMessageListener.class);

        assertNotNull(listener);
        assertEquals("review-created", listener.topic());
        assertEquals("${spring.application.name}-review-created", listener.consumerGroup());
    }

    @ParameterizedTest
    @CsvSource({"true, 10", "false, 5", ", 5"})
    void awardsBasePointsOnce(Boolean hasImages, int expectedPoints) {
        consumer.onMessage(new ReviewCreatedMessage(101L, 202L, 303L, hasImages));

        verify(points).earn(202L, expectedPoints, "REVIEW", "101", "REVIEW:101:EARN", "商品评价获得积分");
        verifyNoMoreInteractions(points);
    }

    @Test
    void replaysReuseKeyButAnotherReviewOnSameOrderGetsItsOwnKey() {
        consumer.onMessage(new ReviewCreatedMessage(101L, 202L, 303L, true));
        consumer.onMessage(new ReviewCreatedMessage(101L, 202L, 303L, true));
        consumer.onMessage(new ReviewCreatedMessage(102L, 202L, 303L, true));

        verify(points, times(2)).earn(202L, 10, "REVIEW", "101", "REVIEW:101:EARN", "商品评价获得积分");
        verify(points).earn(202L, 10, "REVIEW", "102", "REVIEW:102:EARN", "商品评价获得积分");
        verifyNoMoreInteractions(points);
    }

    @Test
    void propagatesOriginalPointsServiceFailure() {
        ReviewCreatedMessage message = new ReviewCreatedMessage(101L, 202L, 303L, false);
        IllegalStateException failure = new IllegalStateException("points unavailable");
        doThrow(failure).when(points).earn(202L, 5, "REVIEW", "101", "REVIEW:101:EARN", "商品评价获得积分");

        assertSame(failure, assertThrows(IllegalStateException.class, () -> consumer.onMessage(message)));
        verify(points).earn(202L, 5, "REVIEW", "101", "REVIEW:101:EARN", "商品评价获得积分");
        verifyNoMoreInteractions(points);
    }
}

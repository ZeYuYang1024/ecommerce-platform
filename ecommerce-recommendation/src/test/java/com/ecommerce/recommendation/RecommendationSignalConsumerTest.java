package com.ecommerce.recommendation;

import com.ecommerce.common.dto.RecommendationSignal;
import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.apache.rocketmq.spring.core.RocketMQListener;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.stream.Stream;

import static com.ecommerce.common.dto.RecommendationSignal.Type.PAID;

class RecommendationSignalConsumerTest {
    private static final List<Long> SPU_IDS = List.of(903L, 802L);
    private static final long OCCURRED_AT = 1735000000123L;
    private static final RecommendationSignal PAYMENT =
            new RecommendationSignal("ORD-971", PAID, 71L, SPU_IDS, null, OCCURRED_AT);

    // This module has no test framework dependency. Run main after Maven test-compile.
    public static void main(String[] args) {
        Class<?> listener = RecommendationSignalConsumer.class;
        check(listener.isAnnotationPresent(Component.class), "missing @Component");
        RocketMQMessageListener registration = listener.getAnnotation(RocketMQMessageListener.class);
        check(registration != null, "missing @RocketMQMessageListener");
        check("recommendation-signal".equals(registration.topic()), "wrong topic");
        check("ecommerce-recommendation-signals".equals(registration.consumerGroup()), "wrong group");

        RecordingService service = new RecordingService();
        RocketMQListener<RecommendationSignal> consumer = new RecommendationSignalConsumer(service);
        malformedSignals().forEach(signal -> {
            consumer.onMessage(signal);
            check(service.calls == 0, "unexpected delegation for " + signal);
        });

        consumer.onMessage(PAYMENT);
        check(service.calls == 1 && service.received == PAYMENT, "expected original payment once");

        service.failure = new IllegalStateException("recording failed");
        try {
            consumer.onMessage(PAYMENT);
            throw new AssertionError("service failure was swallowed");
        } catch (IllegalStateException failure) {
            check(failure == service.failure, "service failure was replaced");
        }
        check(service.calls == 2 && service.received == PAYMENT, "expected one failing call");
    }

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private static final class RecordingService extends RecommendationService {
        int calls;
        RecommendationSignal received;
        IllegalStateException failure;

        RecordingService() {
            super(null, null, null, null, null, false);
        }

        @Override
        void recordSignal(RecommendationSignal signal) {
            calls++;
            received = signal;
            if (failure != null) {
                throw failure;
            }
        }
    }

    private static Stream<RecommendationSignal> malformedSignals() {
        return Stream.of(
                new RecommendationSignal(null, PAID, 71L, SPU_IDS, null, OCCURRED_AT),
                new RecommendationSignal("ORD-971", null, 71L, SPU_IDS, null, OCCURRED_AT),
                new RecommendationSignal("ORD-971", PAID, null, SPU_IDS, null, OCCURRED_AT),
                new RecommendationSignal("ORD-971", PAID, 71L, null, null, OCCURRED_AT),
                new RecommendationSignal("ORD-971", PAID, 71L, SPU_IDS, null, 0L),
                new RecommendationSignal("ORD-971", PAID, 71L, SPU_IDS, null, -1L));
    }
}

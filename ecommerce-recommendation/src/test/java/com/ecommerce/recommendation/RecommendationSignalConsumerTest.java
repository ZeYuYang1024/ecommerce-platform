package com.ecommerce.recommendation;

import com.ecommerce.common.dto.RecommendationSignal;
import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.apache.rocketmq.spring.core.RocketMQListener;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.stream.Stream;

import static com.ecommerce.common.dto.RecommendationSignal.Type.PAID;
import static org.junit.jupiter.api.Assertions.*;

class RecommendationSignalConsumerTest {
    private static final List<Long> SPU_IDS = List.of(903L, 802L);
    private static final long OCCURRED_AT = 1735000000123L;
    private static final RecommendationSignal PAYMENT =
            new RecommendationSignal("ORD-971", PAID, 71L, SPU_IDS, null, OCCURRED_AT);

    private final RecordingService service = new RecordingService();
    private final RocketMQListener<RecommendationSignal> consumer = new RecommendationSignalConsumer(service);

    @Test
    void registersForRecommendationSignals() {
        Class<?> listener = RecommendationSignalConsumer.class;
        assertTrue(listener.isAnnotationPresent(Component.class));
        RocketMQMessageListener registration = listener.getAnnotation(RocketMQMessageListener.class);
        assertNotNull(registration);
        assertEquals("recommendation-signal", registration.topic());
        assertEquals("ecommerce-recommendation-signals", registration.consumerGroup());
    }

    @Test
    void forwardsOriginalPaymentOnce() {
        consumer.onMessage(PAYMENT);

        assertEquals(1, service.calls);
        assertSame(PAYMENT, service.received);
    }

    @Test
    void propagatesOriginalServiceFailure() {
        service.failure = new IllegalStateException("recording failed");

        IllegalStateException thrown = assertThrows(IllegalStateException.class, () -> consumer.onMessage(PAYMENT));

        assertSame(service.failure, thrown);
        assertEquals(1, service.calls);
        assertSame(PAYMENT, service.received);
    }

    @ParameterizedTest
    @MethodSource("malformedSignals")
    void ignoresMalformedSignals(RecommendationSignal signal) {
        consumer.onMessage(signal);

        assertEquals(0, service.calls);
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

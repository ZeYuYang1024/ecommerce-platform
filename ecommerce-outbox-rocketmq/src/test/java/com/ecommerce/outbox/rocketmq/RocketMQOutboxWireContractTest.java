package com.ecommerce.outbox.rocketmq;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.ecommerce.common.config.JacksonConfig;
import com.ecommerce.common.dto.AfterSaleRefundRequest;
import com.ecommerce.common.dto.OrderInventoryMessage;
import com.ecommerce.common.dto.OrderRefundedMessage;
import com.ecommerce.common.dto.RecommendationSignal;
import com.ecommerce.common.outbox.DefaultOutboxRelay;
import com.ecommerce.common.outbox.OutboxLease;
import com.ecommerce.common.outbox.OutboxMessage;
import com.ecommerce.common.outbox.OutboxRelayAutoConfiguration;
import com.ecommerce.common.outbox.OutboxService;
import com.ecommerce.common.outbox.RelayRunResult;
import com.ecommerce.common.outbox.TopicDescriptor;
import com.ecommerce.common.outbox.TopicRegistry;

import org.apache.rocketmq.client.producer.DefaultMQProducer;
import org.apache.rocketmq.client.producer.SendStatus;
import org.apache.rocketmq.common.message.Message;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.apache.rocketmq.spring.support.RocketMQMessageConverter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.InputStream;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

class RocketMQOutboxWireContractTest {

    private static final JsonMapper WIRE_JSON =
            JsonMapper.builder().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();
    private static final int CONFIGURED_TIMEOUT_MS = 4321;

    @ParameterizedTest
    @MethodSource("frozenTopics")
    void sendsFrozenStoredPayloadAsTheOriginalWireObject(String topic, Class<?> type)
            throws Exception {
        try (InputStream resource =
                getClass().getResourceAsStream("/order-phase1/mq/" + topic + ".json")) {
            assertThat(resource).as("frozen sample %s", topic).isNotNull();
            var frozen = WIRE_JSON.readTree(resource);
            var wire = sendThroughTemplate(topic, type, frozen.get("payload").toString());
            assertThat(wire.isObject()).isTrue();
            assertThat(wire).isEqualTo(frozen.get("wire"));
        }
    }

    private static Stream<Arguments> frozenTopics() {
        return Stream.of(
                Arguments.of("after-sale-refund-requested", AfterSaleRefundRequest.class),
                Arguments.of("order-created", OrderInventoryMessage.class),
                Arguments.of("recommendation-signal", RecommendationSignal.class));
    }

    @Test
    void keepsTimestampFormatAndHighPrecisionDecimalThroughTheActualConverter() throws Exception {
        var wire =
                sendThroughTemplate(
                        "order-refunded",
                        OrderRefundedMessage.class,
                        """
{"refundNo":"R-99","orderNo":"order-99","userId":"9007199254740993",
 "refundAmount":1234567890.12345678901234567890,"occurredAt":"2026-05-28 10:02:03",
 "refundType":"PARTIAL","refundStatus":"SUCCESS"}
""");

        assertThat(wire.isObject()).isTrue();
        assertThat(wire.get("occurredAt").asText()).isEqualTo("2026-05-28 10:02:03");
        assertThat(wire.get("refundAmount").isNumber()).isTrue();
        assertThat(wire.get("refundAmount").decimalValue())
                .isEqualByComparingTo(new BigDecimal("1234567890.12345678901234567890"));
        assertThat(wire.get("userId").isIntegralNumber()).isTrue();
        assertThat(wire.get("userId").longValue()).isEqualTo(9007199254740993L);
        assertThat(wire.get("refundType").asText()).isEqualTo("PARTIAL");
        assertThat(wire.get("refundStatus").asText()).isEqualTo("SUCCESS");
    }

    private JsonNode sendThroughTemplate(String topic, Class<?> payloadType, String json)
            throws Exception {
        try (var context = new AnnotationConfigApplicationContext(JacksonConfig.class)) {
            var producer = mock(DefaultMQProducer.class);
            when(producer.getSendMsgTimeout()).thenReturn(CONFIGURED_TIMEOUT_MS);
            when(producer.send(any(Message.class), anyLong()))
                    .thenReturn(RocketMQOutboxTransportTest.result(SendStatus.SEND_OK));

            var template = new RocketMQTemplate();
            template.setProducer(producer);
            template.setMessageConverter(new RocketMQMessageConverter().getMessageConverter());
            var reader =
                    new OutboxRelayAutoConfiguration()
                            .outboxPayloadReader(context.getBean(JsonMapper.class));
            var candidate = new OutboxMessage();
            candidate.setTopic(topic);
            candidate.setPayloadJson(json);
            var lease = new OutboxLease(1L, LocalDateTime.of(2026, 5, 28, 10, 2), 0);
            var service = mock(OutboxService.class);
            when(service.loadPendingBatch(1)).thenReturn(List.of(candidate));
            when(service.markSending(same(candidate))).thenReturn(Optional.of(lease));
            when(service.markSent(same(lease))).thenReturn(true);
            var relay =
                    new DefaultOutboxRelay(
                            service,
                            TopicRegistry.of(List.of(TopicDescriptor.of(topic, payloadType))),
                            reader,
                            new RocketMQOutboxTransport(template),
                            1);

            assertThat(relay.runOnce()).isEqualTo(new RelayRunResult(1, 1, 1, 0, 0, 0, 0, 0));

            var sent = ArgumentCaptor.forClass(Message.class);
            verify(producer).getSendMsgTimeout();
            verify(producer).send(sent.capture(), eq((long) CONFIGURED_TIMEOUT_MS));
            verifyNoMoreInteractions(producer);
            verify(service).markSent(same(lease));
            assertThat(sent.getValue().getTopic()).isEqualTo(topic);
            assertThat(sent.getValue().getTags()).isNullOrEmpty();
            assertThat(sent.getValue().getDelayTimeLevel()).isZero();
            return WIRE_JSON.readTree(sent.getValue().getBody());
        }
    }
}

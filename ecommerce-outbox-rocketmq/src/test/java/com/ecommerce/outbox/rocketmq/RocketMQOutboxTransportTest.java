package com.ecommerce.outbox.rocketmq;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.ecommerce.common.outbox.OutboxSendException;

import org.apache.rocketmq.client.exception.MQBrokerException;
import org.apache.rocketmq.client.exception.MQClientException;
import org.apache.rocketmq.client.producer.SendResult;
import org.apache.rocketmq.client.producer.SendStatus;
import org.apache.rocketmq.remoting.exception.RemotingTimeoutException;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.messaging.MessagingException;
import org.springframework.messaging.converter.MessageConversionException;

import java.util.concurrent.CancellationException;
import java.util.stream.Stream;

@ExtendWith(OutputCaptureExtension.class)
class RocketMQOutboxTransportTest {
    private static final String TOPIC = "event";
    private static final String PRIVATE_PAYLOAD = "payload-marker-140";
    private final RocketMQTemplate template = mock(RocketMQTemplate.class);
    private final RocketMQOutboxTransport transport = new RocketMQOutboxTransport(template);
    private final Payload payload = new Payload(PRIVATE_PAYLOAD);

    @Test
    void sendOkPassesTheSameTopicAndObjectOnceThroughTheDefaultTimeoutOverload() {
        when(template.syncSend(eq(TOPIC), same(payload))).thenReturn(result(SendStatus.SEND_OK));

        assertThatCode(() -> transport.send(TOPIC, payload)).doesNotThrowAnyException();

        verifyDefaultSend();
    }

    @ParameterizedTest
    @NullSource
    @EnumSource(value = SendStatus.class, names = "SEND_OK", mode = EnumSource.Mode.EXCLUDE)
    void unconfirmedStatusIsRetryable(SendStatus status) {
        when(template.syncSend(eq(TOPIC), same(payload))).thenReturn(result(status));

        assertThatThrownBy(() -> transport.send(TOPIC, payload))
                .isExactlyInstanceOf(OutboxSendException.class)
                .hasMessage("RocketMQ send unconfirmed for topic " + TOPIC + ": " + status);

        verifyDefaultSend();
    }

    @Test
    void nullResultIsRetryable() {
        when(template.syncSend(eq(TOPIC), same(payload))).thenReturn(null);

        assertThatThrownBy(() -> transport.send(TOPIC, payload))
                .isExactlyInstanceOf(OutboxSendException.class)
                .hasMessage("RocketMQ send unconfirmed for topic " + TOPIC + ": null");

        verifyDefaultSend();
    }

    @ParameterizedTest
    @MethodSource("checkedSendFailures")
    void templateWrapperIsRetainedAsTheCauseWithoutCopyingSensitiveText(
            Exception cause, CapturedOutput logs) {
        var wrapper = new MessagingException(cause.getMessage(), cause);
        when(template.syncSend(eq(TOPIC), same(payload))).thenThrow(wrapper);

        assertThatThrownBy(() -> transport.send(TOPIC, payload))
                .isExactlyInstanceOf(OutboxSendException.class)
                .hasMessage("RocketMQ send failed for topic " + TOPIC)
                .hasCause(wrapper)
                .hasRootCause(cause);

        assertThat(logs).doesNotContain(PRIVATE_PAYLOAD);
        verifyDefaultSend();
    }

    private static Stream<Exception> checkedSendFailures() {
        return Stream.of(
                new MQClientException(PRIVATE_PAYLOAD, null),
                new RemotingTimeoutException(PRIVATE_PAYLOAD),
                new MQBrokerException(1, PRIVATE_PAYLOAD));
    }

    @Test
    void recognizesCheckedFailureThroughNestedMessagingWrappers() {
        var checked = new MQClientException("nameserver unavailable", null);
        var outer = new MessagingException("outer", new MessagingException("inner", checked));
        when(template.syncSend(eq(TOPIC), same(payload))).thenThrow(outer);

        assertThatThrownBy(() -> transport.send(TOPIC, payload))
                .isExactlyInstanceOf(OutboxSendException.class)
                .hasCause(outer)
                .hasRootCause(checked);
        verifyDefaultSend();
    }

    @ParameterizedTest
    @MethodSource("programmingFailures")
    void programmingFailuresFromTheTemplatePropagateUnchanged(RuntimeException failure) {
        when(template.syncSend(eq(TOPIC), same(payload))).thenThrow(failure);

        assertThatThrownBy(() -> transport.send(TOPIC, payload)).isSameAs(failure);
        verifyDefaultSend();
    }

    private static Stream<RuntimeException> programmingFailures() {
        return Stream.of(
                new IllegalArgumentException("invalid argument"),
                new IllegalStateException("unexpected state"),
                new NullPointerException("unclassified defect"),
                new MessageConversionException("no converter"),
                new MessagingException("unclassified messaging failure"));
    }

    @Test
    void unwrapsTemplateWrappedRuntimeRatherThanTreatingItAsASendFailure() {
        var failure = new IllegalStateException("conversion failed");
        when(template.syncSend(eq(TOPIC), same(payload)))
                .thenThrow(new MessagingException("template", failure));
        assertThatThrownBy(() -> transport.send(TOPIC, payload)).isSameAs(failure);
        verifyDefaultSend();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void interruptionTakesPrecedenceOverAnyCheckedOrRuntimeWrapper(boolean nested) {
        Throwable interrupted = new InterruptedException("shutdown");
        Throwable cause =
                nested
                        ? new MQClientException(
                                "checked wrapper", new IllegalStateException(interrupted))
                        : interrupted;
        var wrapper = new MessagingException("template", cause);
        when(template.syncSend(eq(TOPIC), same(payload))).thenThrow(wrapper);

        try {
            assertThatThrownBy(() -> transport.send(TOPIC, payload)).isSameAs(wrapper);
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
            verifyDefaultSend();
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void anAlreadyInterruptedThreadDoesNotCallTheTemplate() {
        Thread.currentThread().interrupt();
        try {
            assertThatThrownBy(() -> transport.send(TOPIC, payload))
                    .isInstanceOf(CancellationException.class);
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
            verifyNoInteractions(template);
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void aFlagSetByTheTemplatePreventsAnUnconfirmedResultFromEnteringTheRetryPath() {
        when(template.syncSend(eq(TOPIC), same(payload)))
                .thenAnswer(
                        call -> {
                            Thread.currentThread().interrupt();
                            return result(SendStatus.SLAVE_NOT_AVAILABLE);
                        });

        try {
            assertThatThrownBy(() -> transport.send(TOPIC, payload))
                    .isInstanceOf(CancellationException.class);
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
            verifyDefaultSend();
        } finally {
            Thread.interrupted();
        }
    }

    private void verifyDefaultSend() {
        verify(template).syncSend(eq(TOPIC), same(payload));
        verifyNoMoreInteractions(template);
    }

    static SendResult result(SendStatus status) {
        var result = new SendResult();
        result.setSendStatus(status);
        return result;
    }

    private record Payload(String value) {}
}

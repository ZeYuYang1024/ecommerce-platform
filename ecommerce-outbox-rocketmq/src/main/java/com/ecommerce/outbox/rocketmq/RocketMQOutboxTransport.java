package com.ecommerce.outbox.rocketmq;

import com.ecommerce.common.outbox.OutboxSendException;
import com.ecommerce.common.outbox.OutboxTransport;

import org.apache.rocketmq.client.exception.MQBrokerException;
import org.apache.rocketmq.client.exception.MQClientException;
import org.apache.rocketmq.client.producer.SendResult;
import org.apache.rocketmq.client.producer.SendStatus;
import org.apache.rocketmq.remoting.exception.RemotingException;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.springframework.messaging.MessagingException;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Objects;
import java.util.concurrent.CancellationException;

public final class RocketMQOutboxTransport implements OutboxTransport {

    private final RocketMQTemplate template;

    public RocketMQOutboxTransport(RocketMQTemplate template) {
        this.template = Objects.requireNonNull(template, "template");
    }

    @Override
    public void send(String topic, Object payload) {
        checkInterrupted();
        SendResult result;
        try {
            result = template.syncSend(topic, payload);
        } catch (MessagingException failure) {
            throw classify(topic, failure);
        }
        checkInterrupted();
        SendStatus status = result == null ? null : result.getSendStatus();
        if (status != SendStatus.SEND_OK) {
            throw new OutboxSendException(
                    "RocketMQ send unconfirmed for topic " + topic + ": " + status);
        }
    }

    private static RuntimeException classify(String topic, MessagingException failure) {
        if (Thread.currentThread().isInterrupted() || containsInterruption(failure)) {
            Thread.currentThread().interrupt();
            return failure;
        }

        Throwable cause = unwrapMessagingExceptions(failure);
        if (cause instanceof MQClientException
                || cause instanceof RemotingException
                || cause instanceof MQBrokerException) {
            return new OutboxSendException("RocketMQ send failed for topic " + topic, failure);
        }
        return cause instanceof RuntimeException runtime ? runtime : failure;
    }

    private static Throwable unwrapMessagingExceptions(MessagingException failure) {
        var seen = Collections.newSetFromMap(new IdentityHashMap<Throwable, Boolean>());
        Throwable current = failure;
        // Preserve a MessagingException with no cause, such as a converter failing directly.
        while (current instanceof MessagingException
                && current.getCause() != null
                && seen.add(current)) {
            current = current.getCause();
        }
        return current;
    }

    private static boolean containsInterruption(Throwable failure) {
        var seen = Collections.newSetFromMap(new IdentityHashMap<Throwable, Boolean>());
        for (Throwable cause = failure;
                cause != null && seen.add(cause);
                cause = cause.getCause()) {
            if (cause instanceof InterruptedException) {
                return true;
            }
        }
        return false;
    }

    private static void checkInterrupted() {
        if (Thread.currentThread().isInterrupted()) {
            throw new CancellationException("RocketMQ outbox send interrupted");
        }
    }
}

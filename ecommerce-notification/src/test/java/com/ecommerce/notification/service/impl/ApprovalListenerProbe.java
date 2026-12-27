package com.ecommerce.notification.service.impl;

import com.ecommerce.common.dto.MerchantApprovedMessage;
import org.apache.rocketmq.client.consumer.store.ReadOffsetType;
import org.apache.rocketmq.client.consumer.store.RemoteBrokerOffsetStore;
import org.apache.rocketmq.client.hook.ConsumeMessageContext;
import org.apache.rocketmq.client.hook.ConsumeMessageHook;
import org.apache.rocketmq.client.producer.DefaultMQProducer;
import org.apache.rocketmq.client.producer.SendStatus;
import org.apache.rocketmq.common.consumer.ConsumeFromWhere;
import org.apache.rocketmq.common.message.MessageQueue;
import org.apache.rocketmq.spring.autoconfigure.RocketMQAutoConfiguration;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.apache.rocketmq.spring.support.DefaultRocketMQListenerContainer;
import org.apache.rocketmq.spring.support.RocketMQMessageConverter;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;

final class ApprovalListenerProbe implements AutoCloseable {
    static final String TOPIC = "merchant-approved";
    static final String OK = "CONSUME_SUCCESS";
    static final String RETRY = "RECONSUME_LATER";

    record Delivery(String id, String body, long offset, int retries, String result) {}

    private final DefaultMQProducer producer = new DefaultMQProducer("notification-observer-" + UUID.randomUUID());
    private final RocketMQTemplate template = new RocketMQTemplate();
    private final LinkedBlockingQueue<Delivery> deliveries = new LinkedBlockingQueue<>();
    private final String nameserver = System.getenv("MERCHANT_PILOT_NAMESRV");
    final String group = "notification-b4-" + UUID.randomUUID() + "-merchant-approved";
    private final MessageQueue queue;
    private final RemoteBrokerOffsetStore offsets;

    ApprovalListenerProbe(boolean skipEarlierMessages) throws Exception {
        assertThat(nameserver).matches("127\\.0\\.0\\.1:[0-9]+");
        producer.setNamesrvAddr(nameserver);
        producer.setInstanceName("notification-observer-" + UUID.randomUUID());
        producer.start();
        try {
            template.setProducer(producer);
            template.setMessageConverter(new RocketMQMessageConverter().getMessageConverter());
            var queues = producer.fetchPublishMessageQueues(TOPIC);
            assertThat(queues).hasSize(1);
            queue = queues.getFirst();
            var client = producer.getDefaultMQProducerImpl().getmQClientFactory();
            createSandboxGroup();
            offsets = new RemoteBrokerOffsetStore(client, group);
            assertThat(offset()).isIn(-1L, 0L);
            if (skipEarlierMessages) {
                // Set the exact starting position before a listener can begin its first pull.
                long start = producer.maxOffset(queue);
                offsets.updateConsumeOffsetToBroker(queue, start, false);
                assertThat(offset()).isEqualTo(start);
                System.out.printf("NOTIFICATION_TEST_START group=%s offset=%d%n", group, start);
            }
        } catch (Exception | AssertionError failure) {
            close();
            throw failure;
        }
    }

    private void createSandboxGroup() throws Exception {
        String token = System.getenv("MERCHANT_PILOT_TOKEN");
        String broker = System.getenv("MERCHANT_PILOT_BROKER");
        assertThat(token).matches("[a-f0-9]{48}");
        assertThat(broker).isEqualTo("merchant-outbox-pilot-" + token.substring(0, 12) + "-broker");
        assertThat(command("inspect", "--format", "{{index .Config.Labels \"ecommerce.merchant-pilot\"}}", broker))
                .isEqualTo(token);
        assertThat(command("exec", broker, "sh", "mqadmin", "updateSubGroup",
                "-n", "namesrv:9876", "-c", "MerchantPilot", "-g", group, "-q", "1", "-r", "2"))
                .contains("success");
    }

    private static String command(String... args) throws Exception {
        var command = new ArrayList<>(List.of("docker"));
        command.addAll(List.of(args));
        var process = new ProcessBuilder(command).redirectErrorStream(true).start();
        if (!process.waitFor(15, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            throw new IllegalStateException("Timed out provisioning isolated consumer group");
        }
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
        assertThat(process.exitValue()).as(output).isZero();
        return output;
    }

    void configure(AnnotationConfigApplicationContext context) {
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("listener-test", Map.of(
                "rocketmq.name-server", nameserver,
                "rocketmq.consumer.group", group.substring(0, group.length() - "-merchant-approved".length()))));
        context.register(RocketMQAutoConfiguration.class);
        context.getBeanFactory().addBeanPostProcessor(new BeanPostProcessor() {
            @Override
            public Object postProcessAfterInitialization(Object bean, String name) {
                if (bean instanceof DefaultRocketMQListenerContainer container) {
                    var consumer = container.getConsumer();
                    consumer.setConsumeFromWhere(ConsumeFromWhere.CONSUME_FROM_FIRST_OFFSET);
                    consumer.setConsumeThreadMin(1);
                    consumer.setConsumeThreadMax(1);
                    consumer.setMaxReconsumeTimes(2);
                    consumer.setPersistConsumerOffsetInterval(500);
                    consumer.registerConsumeMessageHook(new ConsumeMessageHook() {
                        @Override public String hookName() { return "pilot-observer"; }
                        @Override public void consumeMessageBefore(ConsumeMessageContext context) {}
                        @Override public void consumeMessageAfter(ConsumeMessageContext context) {
                            for (var msg : context.getMsgList()) {
                                var observation = new Delivery(msg.getMsgId(),
                                        new String(msg.getBody(), StandardCharsets.UTF_8),
                                        msg.getQueueOffset(), msg.getReconsumeTimes(), context.getStatus());
                                System.out.printf("NOTIFICATION_ACK group=%s id=%s offset=%d retries=%d result=%s%n",
                                        group, observation.id(), observation.offset(), observation.retries(),
                                        observation.result());
                                deliveries.add(observation);
                            }
                        }
                    });
                }
                return bean;
            }
        });
    }

    void awaitReady(AnnotationConfigApplicationContext context) {
        var containers = context.getBeansOfType(DefaultRocketMQListenerContainer.class);
        assertThat(containers).hasSize(1);
        var container = containers.values().iterator().next();
        assertThat(container.isRunning()).isTrue();
        assertThat(container.getConsumerGroup()).isEqualTo(group);
        assertThat(container.getTopic()).isEqualTo(TOPIC);
        var client = container.getConsumer().getDefaultMQPushConsumerImpl();
        await(() -> client.getRebalanceImpl().getProcessQueueTable().containsKey(queue),
                "assigned " + queue + " for " + group);
    }

    String send(Object payload) {
        var result = payload instanceof String body
                ? template.syncSend(TOPIC, body) : template.syncSend(TOPIC, (MerchantApprovedMessage) payload);
        assertThat(result.getSendStatus()).isEqualTo(SendStatus.SEND_OK);
        return result.getMsgId();
    }

    Delivery take() throws InterruptedException {
        Delivery delivery = deliveries.poll(25, TimeUnit.SECONDS);
        assertThat(delivery).as("listener callback for %s", group).isNotNull();
        return delivery;
    }

    List<Delivery> take(int count) throws InterruptedException {
        var batch = new ArrayList<Delivery>();
        for (int i = 0; i < count; i++) batch.add(take());
        return batch;
    }

    void assertDrained() throws Exception {
        long end = producer.maxOffset(queue);
        await(() -> offset() == end, "persisted broker offset " + end + " for " + group);
        System.out.printf("NOTIFICATION_OFFSET group=%s committed=%d%n", group, end);
        assertThat(deliveries).isEmpty();
    }

    void assertDeadLetters(int count) {
        String topic = "%DLQ%" + group;
        var dlq = new MessageQueue(topic, queue.getBrokerName(), 0);
        // maxOffset reads broker metadata and does not consume the DLQ.
        await(() -> {
            try {
                return producer.maxOffset(dlq) == count;
            } catch (Exception notRoutedYet) {
                return false;
            }
        }, "broker DLQ " + topic + " with " + count + " messages");
        System.out.printf("NOTIFICATION_DLQ topic=%s count=%d%n", topic, count);
    }

    void assertRetryTopicHasMessages() {
        String topic = "%RETRY%" + group;
        var retry = new MessageQueue(topic, queue.getBrokerName(), 0);
        await(() -> {
            try {
                return producer.maxOffset(retry) > 0;
            } catch (Exception notRoutedYet) {
                return false;
            }
        }, "broker retry topic " + topic);
        System.out.printf("NOTIFICATION_RETRY_TOPIC topic=%s%n", topic);
    }

    long offset() {
        return offsets.readOffset(queue, ReadOffsetType.READ_FROM_STORE);
    }

    static void await(BooleanSupplier condition, String evidence) {
        long deadline = System.nanoTime() + Duration.ofSeconds(25).toNanos();
        while (!condition.getAsBoolean()) {
            assertThat(System.nanoTime()).as(evidence).isLessThan(deadline);
            try {
                TimeUnit.MILLISECONDS.sleep(50);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new AssertionError(evidence, interrupted);
            }
        }
    }

    @Override
    public void close() {
        producer.shutdown();
    }
}

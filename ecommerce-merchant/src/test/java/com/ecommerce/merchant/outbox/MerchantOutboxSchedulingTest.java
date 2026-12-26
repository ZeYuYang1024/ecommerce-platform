package com.ecommerce.merchant.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.ecommerce.common.config.JacksonConfig;
import com.ecommerce.common.dto.MerchantApprovedMessage;
import com.ecommerce.common.dto.MerchantClosedMessage;
import com.ecommerce.common.outbox.OutboxRelay;
import com.ecommerce.common.outbox.OutboxRelayAutoConfiguration;
import com.ecommerce.common.outbox.OutboxRelayScheduler;
import com.ecommerce.common.outbox.OutboxService;
import com.ecommerce.common.outbox.TopicRegistry;
import com.ecommerce.outbox.rocketmq.RocketMQOutboxAutoConfiguration;

import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.ScheduledAnnotationBeanPostProcessor;
import org.springframework.scheduling.config.FixedDelayTask;

import java.time.Duration;
import java.util.Arrays;
import java.util.stream.Stream;

class MerchantOutboxSchedulingTest {
    @ParameterizedTest
    @MethodSource("flags")
    void actuallyRegistersAtMostOnePublisherTask(String outbox, String relay) {
        var service = mock(OutboxService.class);
        var runner =
                configuration(service)
                        .withUserConfiguration(MerchantOutboxTopicsConfiguration.class)
                        .withBean(RocketMQTemplate.class, () -> mock(RocketMQTemplate.class));
        if (outbox != null) runner = runner.withPropertyValues("outbox.enabled=" + outbox);
        if (relay != null) runner = runner.withPropertyValues("outbox.relay.enabled=" + relay);

        runner.run(
                context -> {
                    if ("invalid".equals(outbox) || "invalid".equals(relay)) {
                        assertThat(context).hasFailed();
                        assertThat(context.getStartupFailure())
                                .hasStackTraceContaining("must be true or false");
                        verifyNoInteractions(service);
                        return;
                    }
                    assertThat(context).hasNotFailed();
                    var tasks =
                            context.getBean(ScheduledAnnotationBeanPostProcessor.class)
                                    .getScheduledTasks();
                    if (!"true".equals(outbox)) {
                        assertThat(tasks).isEmpty();
                        assertThat(context).doesNotHaveBean(MerchantOutboxPublisher.class);
                        assertThat(context).doesNotHaveBean(OutboxRelayScheduler.class);
                        verifyNoInteractions(service);
                        return;
                    }

                    boolean relayEnabled = "true".equals(relay);
                    var target =
                            relayEnabled
                                    ? OutboxRelayScheduler.class
                                    : MerchantOutboxPublisher.class;
                    assertThat(tasks)
                            .singleElement()
                            .satisfies(
                                    task -> {
                                        assertThat(task.getTask())
                                                .isInstanceOfSatisfying(
                                                        FixedDelayTask.class,
                                                        interval ->
                                                                assertThat(
                                                                                interval
                                                                                        .getIntervalDuration())
                                                                        .isEqualTo(
                                                                                Duration.ofSeconds(
                                                                                        5)));
                                        assertThat(context.getBeansOfType(target)).hasSize(1);
                                        task.getTask().getRunnable().run();
                                    });
                    verify(service).loadPendingBatch(20);
                    if (relayEnabled) {
                        assertThat(context).hasSingleBean(OutboxRelay.class);
                        assertThat(context).doesNotHaveBean(MerchantOutboxPublisher.class);
                        var registry = context.getBean(TopicRegistry.class);
                        assertThat(registry.topics())
                                .containsExactlyInAnyOrder("merchant-approved", "merchant-closed");
                        assertThat(registry.find("merchant-approved").orElseThrow().payloadType())
                                .isEqualTo(MerchantApprovedMessage.class);
                        assertThat(registry.find("merchant-closed").orElseThrow().payloadType())
                                .isEqualTo(MerchantClosedMessage.class);
                    } else {
                        assertThat(context).hasSingleBean(MerchantOutboxPublisher.class);
                        assertThat(context).doesNotHaveBean(OutboxRelayScheduler.class);
                    }
                });
    }

    static Stream<Arguments> flags() {
        String[] flags = {null, "false", "true", "invalid"};
        return Arrays.stream(flags).flatMap(o -> Arrays.stream(flags).map(r -> Arguments.of(o, r)));
    }

    @Test
    void missingTemplateWhenRelayIsEnabledFailsInsteadOfFallingBack() {
        var service = mock(OutboxService.class);
        configuration(service)
                .withUserConfiguration(MerchantOutboxTopicsConfiguration.class)
                .withPropertyValues("outbox.enabled=true", "outbox.relay.enabled=true")
                .run(
                        context -> {
                            assertThat(context).hasFailed();
                            assertThat(context.getStartupFailure())
                                    .hasStackTraceContaining("RocketMQTemplate");
                            verifyNoInteractions(service);
                        });
    }

    @Test
    void commonStillFailsFastWhenRegistryIsMissing() {
        var service = mock(OutboxService.class);
        configuration(service)
                .withPropertyValues("outbox.enabled=true", "outbox.relay.enabled=true")
                .withBean(RocketMQTemplate.class, () -> mock(RocketMQTemplate.class))
                .run(
                        context -> {
                            assertThat(context).hasFailed();
                            assertThat(context.getStartupFailure())
                                    .hasStackTraceContaining("TopicRegistry");
                            verifyNoInteractions(service);
                        });
    }

    private static ApplicationContextRunner configuration(OutboxService service) {
        return new ApplicationContextRunner()
                .withConfiguration(
                        AutoConfigurations.of(
                                RocketMQOutboxAutoConfiguration.class,
                                OutboxRelayAutoConfiguration.class))
                .withUserConfiguration(
                        JacksonConfig.class, MerchantOutboxPublisher.class, Scheduling.class)
                .withBean(OutboxService.class, () -> service)
                .withBean(TaskScheduler.class, () -> mock(TaskScheduler.class));
    }

    @Configuration(proxyBeanMethods = false)
    @EnableScheduling
    static class Scheduling {}
}

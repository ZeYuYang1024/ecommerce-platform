package com.ecommerce.outbox.rocketmq;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.ecommerce.common.config.JacksonConfig;
import com.ecommerce.common.outbox.OutboxRelay;
import com.ecommerce.common.outbox.OutboxRelayAutoConfiguration;
import com.ecommerce.common.outbox.OutboxRelayScheduler;
import com.ecommerce.common.outbox.OutboxService;
import com.ecommerce.common.outbox.OutboxTransport;
import com.ecommerce.common.outbox.TopicDescriptor;
import com.ecommerce.common.outbox.TopicRegistry;

import org.apache.rocketmq.client.producer.DefaultMQProducer;
import org.apache.rocketmq.spring.autoconfigure.RocketMQAutoConfiguration;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.LazyInitializationBeanFactoryPostProcessor;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.context.annotation.ImportCandidates;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.util.Arrays;
import java.util.List;

class RocketMQOutboxAutoConfigurationTest {

    private static final String OUTBOX_ON = "outbox.enabled=true";
    private static final String RELAY_ON = "outbox.relay.enabled=true";

    private final ApplicationContextRunner runner =
            new ApplicationContextRunner()
                    .withConfiguration(
                            AutoConfigurations.of(
                                    OutboxRelayAutoConfiguration.class,
                                    RocketMQOutboxAutoConfiguration.class));

    @ParameterizedTest
    @ValueSource(
            strings = {
                "",
                "outbox.enabled=false,outbox.relay.enabled=false",
                "outbox.enabled=false,outbox.relay.enabled=true",
                "outbox.relay.enabled=true",
                "outbox.enabled=true,outbox.relay.enabled=false",
                "outbox.enabled=true"
            })
    void phaseTwoDefaultsAndEitherDisabledSwitchRegisterNoTransportOrRelay(String values) {
        runner.withPropertyValues(values.isEmpty() ? new String[0] : values.split(","))
                .withBean(RocketMQTemplate.class, () -> mock(RocketMQTemplate.class))
                .run(
                        context -> {
                            assertThat(context).hasNotFailed();
                            assertThat(context).doesNotHaveBean(OutboxTransport.class);
                            assertThat(context).doesNotHaveBean(OutboxRelay.class);
                            assertThat(context).doesNotHaveBean(OutboxRelayScheduler.class);
                        });
    }

    @Test
    void missingTemplateClassSkipsAdapterAndKeepsCommonFailFast() {
        withRegistry(enabled())
                .withClassLoader(new FilteredClassLoader(RocketMQTemplate.class))
                .run(
                        context ->
                                assertThat(context.getStartupFailure())
                                        .hasStackTraceContaining(
                                                "No qualifying bean of type"
                                                    + " 'com.ecommerce.common.outbox.OutboxTransport'"));
    }

    @Test
    void missingTemplateBeanFailsAtStartupEvenWithBootLazyInitialization() {
        withRegistry(enabled())
                .withInitializer(
                        context ->
                                context.addBeanFactoryPostProcessor(
                                        new LazyInitializationBeanFactoryPostProcessor()))
                .run(
                        context ->
                                assertThat(context.getStartupFailure())
                                        .hasStackTraceContaining(
                                                "No qualifying bean of type"
                                                    + " 'org.apache.rocketmq.spring.core.RocketMQTemplate'"));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void customTransportBacksOffWithOrWithoutSdkTemplateClass(boolean sdkClassAvailable) {
        OutboxTransport custom = (topic, payload) -> {};
        var configuration = withRegistry(enabled()).withBean(OutboxTransport.class, () -> custom);
        if (sdkClassAvailable) {
            configuration =
                    configuration.withBean(
                            RocketMQTemplate.class, () -> mock(RocketMQTemplate.class));
        } else {
            configuration =
                    configuration.withClassLoader(new FilteredClassLoader(RocketMQTemplate.class));
        }
        configuration.run(
                context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(OutboxTransport.class);
                    assertThat(context.getBean(OutboxTransport.class)).isSameAs(custom);
                    assertThat(context).doesNotHaveBean("rocketMQOutboxTransport");
                    assertThat(context).hasSingleBean(OutboxRelayScheduler.class);
                });
    }

    @Test
    void customTransportBacksOffWhenTemplateClassExistsButNoTemplateBeanIsConfigured() {
        OutboxTransport custom = (topic, payload) -> {};
        withRegistry(enabled())
                .withBean(OutboxTransport.class, () -> custom)
                .run(
                        context -> {
                            assertThat(context).hasNotFailed();
                            assertThat(context).hasSingleBean(OutboxTransport.class);
                            assertThat(context.getBean(OutboxTransport.class)).isSameAs(custom);
                            assertThat(context).doesNotHaveBean(RocketMQTemplate.class);
                        });
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void missingOrEmptyRegistryStillFailsWithInjectedTemplateAndLazyLoading(boolean empty) {
        var configuration =
                enabled()
                        .withBean(RocketMQTemplate.class, () -> mock(RocketMQTemplate.class))
                        .withInitializer(
                                context ->
                                        context.addBeanFactoryPostProcessor(
                                                new LazyInitializationBeanFactoryPostProcessor()))
                        .withBean(OutboxRelay.class, () -> mock(OutboxRelay.class));
        if (empty) {
            configuration =
                    configuration.withBean(TopicRegistry.class, () -> TopicRegistry.of(List.of()));
        }
        configuration.run(
                context ->
                        assertThat(context.getStartupFailure())
                                .hasStackTraceContaining(
                                        empty
                                                ? "requires a non-empty TopicRegistry"
                                                : "No qualifying bean of type"
                                                      + " 'com.ecommerce.common.outbox.TopicRegistry'"));
    }

    @Test
    void autoConfigsProvideSdkTemplateBeforeAdapterAndCommonRelayWithoutDuplicateScheduler() {
        assertThat(
                        ImportCandidates.load(AutoConfiguration.class, getClass().getClassLoader())
                                .getCandidates())
                .contains(RocketMQOutboxAutoConfiguration.class.getName());
        var fakeProducer = mock(DefaultMQProducer.class);

        withRegistry(enabled())
                .withBean(
                        RocketMQAutoConfiguration.PRODUCER_BEAN_NAME,
                        DefaultMQProducer.class,
                        () -> fakeProducer)
                .withConfiguration(AutoConfigurations.of(RocketMQAutoConfiguration.class))
                .run(
                        context -> {
                            assertThat(context).hasNotFailed();
                            assertThat(context).hasSingleBean(RocketMQTemplate.class);
                            assertThat(context.getBean(RocketMQTemplate.class).getProducer())
                                    .isSameAs(fakeProducer);
                            assertThat(context).hasSingleBean(OutboxTransport.class);
                            assertThat(context.getBean(OutboxTransport.class))
                                    .isInstanceOf(RocketMQOutboxTransport.class);
                            assertThat(context).hasSingleBean(OutboxRelay.class);
                            assertThat(context).hasSingleBean(OutboxRelayScheduler.class);
                            assertThat(
                                            Arrays.asList(
                                                    context.getBeanFactory()
                                                            .getBeanDefinitionNames()))
                                    .containsSubsequence(
                                            "rocketMQTemplate",
                                            "rocketMQOutboxTransport",
                                            "outboxRelayStartupValidation");
                        });
    }

    private ApplicationContextRunner enabled() {
        return runner.withPropertyValues(OUTBOX_ON, RELAY_ON)
                .withUserConfiguration(JacksonConfig.class)
                .withBean(OutboxService.class, () -> mock(OutboxService.class));
    }

    private static ApplicationContextRunner withRegistry(ApplicationContextRunner runner) {
        return runner.withBean(
                TopicRegistry.class,
                () -> TopicRegistry.of(List.of(TopicDescriptor.of("event", String.class))));
    }
}

package com.ecommerce.common.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.ecommerce.common.config.JacksonConfig;

import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.SqlSessionFactory;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.LazyInitializationBeanFactoryPostProcessor;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.context.annotation.ImportCandidates;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.ScheduledAnnotationBeanPostProcessor;
import org.springframework.scheduling.config.FixedDelayTask;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import javax.sql.DataSource;

class OutboxRelayAutoConfigurationTest {

    private static final String OUTBOX_ON = "outbox.enabled=true";
    private static final String RELAY_ON = "outbox.relay.enabled=true";

    private final ApplicationContextRunner runner =
            new ApplicationContextRunner()
                    .withConfiguration(AutoConfigurations.of(OutboxRelayAutoConfiguration.class));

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
    void disabledRelayHasNoRelayBeansAndDoesNotRequireDependencies(String values) {
        runner.withPropertyValues(values.isEmpty() ? new String[0] : values.split(","))
                .run(
                        context -> {
                            assertThat(context).hasNotFailed();
                            assertThat(context).doesNotHaveBean(OutboxRelay.class);
                            assertThat(context).doesNotHaveBean(OutboxRelayScheduler.class);
                            assertThat(context).doesNotHaveBean(OutboxPayloadReader.class);
                            assertThat(context).doesNotHaveBean(OutboxPublisherProperties.class);
                            assertThat(context).doesNotHaveBean("outboxRelayStartupValidation");
                        });
    }

    @Test
    void resolvesExistingOutboxAutoConfigurationAndRespectsBothDefaults() {
        var factory = mock(SqlSessionFactory.class);
        var configuration = new org.apache.ibatis.session.Configuration();
        configuration.setEnvironment(
                new Environment("test", new JdbcTransactionFactory(), mock(DataSource.class)));
        when(factory.getConfiguration()).thenReturn(configuration);
        assertThat(
                        ImportCandidates.load(AutoConfiguration.class, getClass().getClassLoader())
                                .getCandidates())
                .contains(
                        OutboxAutoConfiguration.class.getName(),
                        OutboxRelayAutoConfiguration.class.getName());

        withEndpoints(
                        runner.withConfiguration(
                                AutoConfigurations.of(OutboxAutoConfiguration.class)))
                .withPropertyValues(OUTBOX_ON, RELAY_ON)
                .withBean(SqlSessionFactory.class, () -> factory)
                .withUserConfiguration(JacksonConfig.class)
                .run(
                        context -> {
                            assertThat(context).hasNotFailed();
                            assertThat(context).hasSingleBean(OutboxService.class);
                            assertThat(context).hasSingleBean(OutboxMapper.class);
                            assertThat(context).hasSingleBean(OutboxPayloadSerializer.class);
                            assertThat(context).hasSingleBean(OutboxRelay.class);
                            assertThat(context).hasSingleBean(OutboxPayloadReader.class);
                            assertThat(context).hasSingleBean(OutboxRelayScheduler.class);
                            var properties = context.getBean(OutboxPublisherProperties.class);
                            assertThat(properties.getBatchSize()).isEqualTo(20);
                            assertThat(properties.getFixedDelayMs()).isEqualTo(5000);
                            assertThat(context)
                                    .doesNotHaveBean(ScheduledAnnotationBeanPostProcessor.class);
                        });
    }

    @Test
    void usesTheConfiguredMapperAndRegistersExactlyOneScheduledTaskWithBoundDelay() {
        var service = mock(OutboxService.class);
        var transport = mock(OutboxTransport.class);
        var message = new OutboxMessage();
        message.setTopic("event");
        message.setPayloadJson("{\"time\":\"29/05/2026 10:11:12\"}");
        var lease = new OutboxLease(1L, LocalDateTime.of(2026, 5, 29, 10, 13), 0);
        when(service.loadPendingBatch(7)).thenReturn(List.of(message));
        when(service.markSending(message)).thenReturn(Optional.of(lease));
        when(service.markSent(same(lease))).thenReturn(true);

        runner.withInitializer(
                        context ->
                                context.addBeanFactoryPostProcessor(
                                        new LazyInitializationBeanFactoryPostProcessor()))
                .withPropertyValues(
                        OUTBOX_ON,
                        RELAY_ON,
                        "outbox.publisher.batch-size=7",
                        "outbox.publisher.fixed-delay-ms=123",
                        "app.jackson.datetime-format=dd/MM/yyyy HH:mm:ss")
                .withUserConfiguration(JacksonConfig.class, Scheduling.class)
                .withBean(TaskScheduler.class, () -> mock(TaskScheduler.class))
                .withBean(OutboxService.class, () -> service)
                .withBean(TopicRegistry.class, () -> registry())
                .withBean(OutboxTransport.class, () -> transport)
                .run(
                        context -> {
                            assertThat(context).hasNotFailed();
                            assertThat(context).hasSingleBean(OutboxRelayScheduler.class);
                            var processor =
                                    context.getBean(ScheduledAnnotationBeanPostProcessor.class);
                            assertThat(processor.getScheduledTasks())
                                    .singleElement()
                                    .satisfies(
                                            task -> {
                                                assertThat(task.getTask())
                                                        .isInstanceOfSatisfying(
                                                                FixedDelayTask.class,
                                                                fixedDelay ->
                                                                        assertThat(
                                                                                        fixedDelay
                                                                                                .getIntervalDuration())
                                                                                .isEqualTo(
                                                                                        Duration
                                                                                                .ofMillis(
                                                                                                        123)));
                                                task.getTask().getRunnable().run();
                                            });
                        });

        verify(transport).send("event", new Payload(LocalDateTime.of(2026, 5, 29, 10, 11, 12)));
        verify(service).markSent(same(lease));
    }

    @Test
    void customRegistryReaderAndTransportAreUsedWithoutRequiringAnApplicationMapper() {
        TopicRegistry registry =
                new TopicRegistry() {
                    @Override
                    public Optional<TopicDescriptor> find(String topic) {
                        return "custom".equals(topic)
                                ? Optional.of(TopicDescriptor.of(topic, String.class))
                                : Optional.empty();
                    }

                    @Override
                    public Set<String> topics() {
                        return Set.of("custom");
                    }
                };
        OutboxPayloadReader reader = (json, type) -> "custom-decoded";
        var transport = mock(OutboxTransport.class);
        var service = mock(OutboxService.class);
        var message = new OutboxMessage();
        message.setTopic("custom");
        message.setPayloadJson("decoded by the supplied reader");
        var lease = new OutboxLease(1L, LocalDateTime.of(2026, 5, 29, 10, 13), 0);
        when(service.loadPendingBatch(20)).thenReturn(List.of(message));
        when(service.markSending(message)).thenReturn(Optional.of(lease));
        when(service.markSent(same(lease))).thenReturn(true);

        runner.withPropertyValues(OUTBOX_ON, RELAY_ON)
                .withBean(OutboxService.class, () -> service)
                .withBean(TopicRegistry.class, () -> registry)
                .withBean(OutboxTransport.class, () -> transport)
                .withBean(OutboxPayloadReader.class, () -> reader)
                .run(
                        context -> {
                            assertThat(context).hasNotFailed();
                            assertThat(context).hasSingleBean(OutboxPayloadReader.class);
                            assertThat(context.getBean(OutboxPayloadReader.class)).isSameAs(reader);
                            assertThat(context.getBean(TopicRegistry.class)).isSameAs(registry);
                            assertThat(context.getBean(OutboxTransport.class)).isSameAs(transport);
                            assertThat(context.getBean(OutboxRelay.class).runOnce().sent())
                                    .isEqualTo(1);
                        });
        verify(transport).send("custom", "custom-decoded");
    }

    @ParameterizedTest
    @ValueSource(strings = {"registry", "transport", "empty"})
    void missingOrEmptyDependencyFailsAtStartupWithTheDefaultRelay(String fault) {
        verifyStartupFailure(
                runner.withPropertyValues(OUTBOX_ON, RELAY_ON)
                        .withUserConfiguration(JacksonConfig.class)
                        .withBean(OutboxService.class, () -> mock(OutboxService.class)),
                fault);
    }

    @ParameterizedTest
    @ValueSource(strings = {"registry", "transport", "empty"})
    void customRelayCannotBypassStartupValidationEvenWithBootLazyInitialization(String fault) {
        verifyStartupFailure(
                runner.withPropertyValues(OUTBOX_ON, RELAY_ON)
                        .withInitializer(
                                context ->
                                        context.addBeanFactoryPostProcessor(
                                                new LazyInitializationBeanFactoryPostProcessor()))
                        .withBean(OutboxRelay.class, () -> mock(OutboxRelay.class)),
                fault);
    }

    @Test
    void validCustomRelayIsTheOnlyRelayAndIsCalledByTheDefaultScheduler() {
        OutboxRelay relay = mock(OutboxRelay.class);
        when(relay.runOnce()).thenReturn(new RelayRunResult(0, 0, 0, 0, 0, 0, 0, 0));

        withEndpoints(runner.withPropertyValues(OUTBOX_ON, RELAY_ON))
                .withBean(OutboxRelay.class, () -> relay)
                .withBean(OutboxPayloadReader.class, () -> (json, type) -> null)
                .run(
                        context -> {
                            assertThat(context).hasNotFailed();
                            assertThat(context).hasSingleBean(OutboxRelay.class);
                            assertThat(context.getBean(OutboxRelay.class)).isSameAs(relay);
                            context.getBean(OutboxRelayScheduler.class).poll();
                        });
        verify(relay).runOnce();
    }

    @ParameterizedTest
    @ValueSource(strings = {"outbox.publisher.batch-size=0", "outbox.publisher.fixed-delay-ms=-1"})
    void rejectsInvalidPublisherSettingsEvenWhenTheRelayImplementationIsOverridden(
            String property) {
        withEndpoints(runner.withPropertyValues(OUTBOX_ON, RELAY_ON, property))
                .withInitializer(
                        context ->
                                context.addBeanFactoryPostProcessor(
                                        new LazyInitializationBeanFactoryPostProcessor()))
                .withBean(OutboxRelay.class, () -> mock(OutboxRelay.class))
                .run(
                        context ->
                                assertThat(context.getStartupFailure())
                                        .hasStackTraceContaining("greater than 0"));
    }

    private static void verifyStartupFailure(ApplicationContextRunner configuration, String fault) {
        if (!"registry".equals(fault)) {
            configuration =
                    configuration.withBean(
                            TopicRegistry.class,
                            () -> "empty".equals(fault) ? TopicRegistry.of(List.of()) : registry());
        }
        if (!"transport".equals(fault)) {
            configuration =
                    configuration.withBean(OutboxTransport.class, () -> (topic, payload) -> {});
        }
        String expected =
                switch (fault) {
                    case "registry" ->
                            "No qualifying bean of type"
                                + " 'com.ecommerce.common.outbox.TopicRegistry'";
                    case "transport" ->
                            "No qualifying bean of type"
                                + " 'com.ecommerce.common.outbox.OutboxTransport'";
                    case "empty" -> "requires a non-empty TopicRegistry";
                    default -> throw new AssertionError(fault);
                };
        configuration.run(
                context ->
                        assertThat(context.getStartupFailure()).hasStackTraceContaining(expected));
    }

    private static ApplicationContextRunner withEndpoints(ApplicationContextRunner runner) {
        return runner.withBean(TopicRegistry.class, OutboxRelayAutoConfigurationTest::registry)
                .withBean(OutboxTransport.class, () -> (topic, payload) -> {});
    }

    private static TopicRegistry registry() {
        return TopicRegistry.of(List.of(TopicDescriptor.of("event", Payload.class)));
    }

    private record Payload(LocalDateTime time) {}

    @Configuration(proxyBeanMethods = false)
    @EnableScheduling
    static class Scheduling {}
}

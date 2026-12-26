package com.ecommerce.common.outbox;

import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Lazy;

import tools.jackson.databind.json.JsonMapper;

@AutoConfiguration(after = OutboxAutoConfiguration.class)
@ConditionalOnProperty(
        name = {"outbox.enabled", "outbox.relay.enabled"},
        havingValue = "true")
@EnableConfigurationProperties(OutboxPublisherProperties.class)
public class OutboxRelayAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public OutboxPayloadReader outboxPayloadReader(JsonMapper mapper) {
        return new JacksonOutboxPayloadReader(mapper);
    }

    @Bean
    @Lazy(false)
    public SmartInitializingSingleton outboxRelayStartupValidation(
            TopicRegistry registry,
            OutboxTransport transport,
            OutboxPublisherProperties properties) {
        // Require a transport and validate bound properties at startup, even with a custom Relay.
        return () -> {
            if (registry.topics().isEmpty()) {
                throw new IllegalStateException(
                        "Enabled Outbox Relay requires a non-empty TopicRegistry");
            }
        };
    }

    @Bean
    @ConditionalOnMissingBean
    public OutboxRelay outboxRelay(
            OutboxService service,
            TopicRegistry registry,
            OutboxPayloadReader reader,
            OutboxTransport transport,
            OutboxPublisherProperties properties) {
        return new DefaultOutboxRelay(
                service, registry, reader, transport, properties.getBatchSize());
    }

    @Bean
    @Lazy(false)
    @ConditionalOnMissingBean
    public OutboxRelayScheduler outboxRelayScheduler(OutboxRelay relay) {
        return new OutboxRelayScheduler(relay);
    }
}

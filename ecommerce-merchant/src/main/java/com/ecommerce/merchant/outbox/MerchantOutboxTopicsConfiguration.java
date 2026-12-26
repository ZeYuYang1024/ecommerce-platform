package com.ecommerce.merchant.outbox;

import com.ecommerce.common.dto.MerchantApprovedMessage;
import com.ecommerce.common.dto.MerchantClosedMessage;
import com.ecommerce.common.outbox.TopicDescriptor;
import com.ecommerce.common.outbox.TopicRegistry;

import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;
import org.springframework.core.env.Environment;

import java.util.List;

@Configuration(proxyBeanMethods = false)
public class MerchantOutboxTopicsConfiguration {

    @Bean
    @ConditionalOnProperty(
            name = {"outbox.enabled", "outbox.relay.enabled"},
            havingValue = "true")
    public TopicRegistry merchantOutboxTopics() {
        return TopicRegistry.of(
                List.of(
                        TopicDescriptor.of("merchant-approved", MerchantApprovedMessage.class),
                        TopicDescriptor.of(
                                MerchantClosedMessage.TOPIC, MerchantClosedMessage.class)));
    }

    @Bean
    @Lazy(false)
    public SmartInitializingSingleton merchantOutboxSwitchValidation(Environment environment) {
        return () -> {
            requireBooleanWhenPresent(environment, "outbox.enabled");
            requireBooleanWhenPresent(environment, "outbox.relay.enabled");
        };
    }

    private static void requireBooleanWhenPresent(Environment environment, String property) {
        String value = environment.getProperty(property);
        if (value != null && !"true".equalsIgnoreCase(value) && !"false".equalsIgnoreCase(value)) {
            throw new IllegalStateException(property + " must be true or false when configured");
        }
    }
}

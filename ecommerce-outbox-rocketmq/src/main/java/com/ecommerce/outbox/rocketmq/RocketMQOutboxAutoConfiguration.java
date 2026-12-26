package com.ecommerce.outbox.rocketmq;

import com.ecommerce.common.outbox.OutboxRelayAutoConfiguration;
import com.ecommerce.common.outbox.OutboxTransport;

import org.apache.rocketmq.spring.autoconfigure.RocketMQAutoConfiguration;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;

@AutoConfiguration(
        after = RocketMQAutoConfiguration.class,
        before = OutboxRelayAutoConfiguration.class)
@ConditionalOnClass(RocketMQTemplate.class)
@ConditionalOnProperty(
        name = {"outbox.enabled", "outbox.relay.enabled"},
        havingValue = "true")
public class RocketMQOutboxAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean(OutboxTransport.class)
    public OutboxTransport rocketMQOutboxTransport(RocketMQTemplate template) {
        return new RocketMQOutboxTransport(template);
    }
}

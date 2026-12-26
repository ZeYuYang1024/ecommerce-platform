package com.ecommerce.common.outbox;

import java.util.Optional;
import java.util.Set;

/** Explicit local mappings for the topics a Relay may publish. */
public interface TopicRegistry {

    Optional<TopicDescriptor> find(String topic);

    Set<String> topics();

    static TopicRegistry of(Iterable<TopicDescriptor> descriptors) {
        return DefaultTopicRegistry.of(descriptors);
    }
}

package com.ecommerce.common.outbox;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

final class DefaultTopicRegistry implements TopicRegistry {

    private final Map<String, TopicDescriptor> descriptors;

    private DefaultTopicRegistry(Map<String, TopicDescriptor> descriptors) {
        this.descriptors = descriptors;
    }

    static TopicRegistry of(Iterable<TopicDescriptor> descriptors) {
        Map<String, TopicDescriptor> byTopic = new LinkedHashMap<>();
        for (TopicDescriptor descriptor : descriptors) {
            if (byTopic.putIfAbsent(descriptor.topic(), descriptor) != null) {
                throw new IllegalStateException(
                        "Duplicate outbox topic registration: " + descriptor.topic());
            }
        }
        return new DefaultTopicRegistry(Collections.unmodifiableMap(byTopic));
    }

    @Override
    public Optional<TopicDescriptor> find(String topic) {
        return Optional.ofNullable(descriptors.get(topic));
    }

    @Override
    public Set<String> topics() {
        return descriptors.keySet();
    }
}

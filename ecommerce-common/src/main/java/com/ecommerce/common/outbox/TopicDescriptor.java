package com.ecommerce.common.outbox;

/** Associates an exact topic name with a type explicitly chosen by the publisher. */
public record TopicDescriptor(String topic, Class<?> payloadType) {

    public TopicDescriptor {
        if (topic == null || topic.isBlank()) {
            throw new IllegalArgumentException("outbox topic must not be blank");
        }
        if (topic.codePointCount(0, topic.length()) > 128) {
            throw new IllegalArgumentException("outbox topic exceeds 128 characters: " + topic);
        }
        if (payloadType == null) {
            throw new IllegalArgumentException(
                    "outbox payloadType must not be null for topic " + topic);
        }
    }

    public static TopicDescriptor of(String topic, Class<?> payloadType) {
        return new TopicDescriptor(topic, payloadType);
    }
}

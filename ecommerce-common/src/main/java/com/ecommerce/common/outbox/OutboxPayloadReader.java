package com.ecommerce.common.outbox;

@FunctionalInterface
public interface OutboxPayloadReader {

    /** Input errors throw InvalidOutboxPayloadException. Programming errors propagate unchanged. */
    Object read(String json, Class<?> payloadType);
}

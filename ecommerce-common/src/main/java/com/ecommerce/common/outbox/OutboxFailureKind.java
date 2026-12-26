package com.ecommerce.common.outbox;

public enum OutboxFailureKind {
    UNKNOWN_TOPIC,
    INVALID_PAYLOAD,
    PERMANENT_SEND_FAILURE,
    RETRYABLE_SEND_FAILURE;

    public String format(String detail) {
        return name() + ": " + (detail == null ? "" : detail);
    }
}

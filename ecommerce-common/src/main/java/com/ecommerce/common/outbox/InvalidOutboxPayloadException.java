package com.ecommerce.common.outbox;

public class InvalidOutboxPayloadException extends RuntimeException {

    private final String payloadType;

    public InvalidOutboxPayloadException(String payloadType, Throwable cause) {
        super("Cannot deserialize outbox payload to " + payloadType, cause);
        this.payloadType = payloadType;
    }

    public String getPayloadType() {
        return payloadType;
    }
}

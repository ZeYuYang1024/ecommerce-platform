package com.ecommerce.common.outbox;

public class OutboxSendException extends RuntimeException {

    public OutboxSendException(String message) {
        super(message);
    }

    public OutboxSendException(String message, Throwable cause) {
        super(message, cause);
    }
}

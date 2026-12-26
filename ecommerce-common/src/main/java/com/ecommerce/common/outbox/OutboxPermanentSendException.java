package com.ecommerce.common.outbox;

public class OutboxPermanentSendException extends OutboxSendException {

    public OutboxPermanentSendException(String message) {
        super(message);
    }

    public OutboxPermanentSendException(String message, Throwable cause) {
        super(message, cause);
    }
}

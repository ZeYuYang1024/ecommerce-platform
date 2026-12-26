package com.ecommerce.common.outbox;

@FunctionalInterface
public interface OutboxTransport {

    /**
     * A normal return confirms the transport's success contract. Throw OutboxSendException for
     * retryable failures or OutboxPermanentSendException for known permanent failures. Use
     * diagnostic details suitable for storing in the outbox. On interruption restore the thread
     * flag and propagate the failure.
     */
    void send(String topic, Object payload);
}

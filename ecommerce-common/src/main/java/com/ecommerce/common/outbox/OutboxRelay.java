package com.ecommerce.common.outbox;

public interface OutboxRelay {

    /**
     * Processes one batch. An aborted or interrupted batch throws instead of returning a summary.
     */
    RelayRunResult runOnce();
}

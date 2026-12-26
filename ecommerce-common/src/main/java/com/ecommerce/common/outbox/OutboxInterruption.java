package com.ecommerce.common.outbox;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.concurrent.CancellationException;

final class OutboxInterruption {

    private OutboxInterruption() {}

    static void check() {
        if (Thread.currentThread().isInterrupted()) {
            throw new CancellationException("Outbox relay interrupted");
        }
    }

    static boolean restore(Throwable failure) {
        if (Thread.currentThread().isInterrupted()) {
            return true;
        }
        var seen = Collections.newSetFromMap(new IdentityHashMap<Throwable, Boolean>());
        for (Throwable cause = failure;
                cause != null && seen.add(cause);
                cause = cause.getCause()) {
            if (cause instanceof InterruptedException) {
                Thread.currentThread().interrupt();
                return true;
            }
        }
        return false;
    }
}

package com.ecommerce.common.outbox;

import java.time.LocalDateTime;

/**
 * Snapshot of a successful claim. The deadline matches the stored DATETIME(0) value.
 * Instances sharing an outbox must use synchronized clocks, a common fixed-offset time zone,
 * and consistent JDBC time mapping. Clock jumps and a manual reset can reuse both the
 * deadline and retry count (ABA), so the deadline is not a globally unique fencing token.
 */
public record OutboxLease(Long messageId, LocalDateTime leaseUntil, int retryCount) {

    public OutboxLease {
        if (messageId == null) {
            throw new IllegalArgumentException("messageId must not be null");
        }
        if (leaseUntil == null || leaseUntil.getNano() != 0) {
            throw new IllegalArgumentException("leaseUntil must have second precision");
        }
        if (retryCount < 0) {
            throw new IllegalArgumentException("retryCount must not be negative");
        }
    }
}

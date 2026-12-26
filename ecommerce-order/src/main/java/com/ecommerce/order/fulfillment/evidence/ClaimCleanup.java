package com.ecommerce.order.fulfillment.evidence;

/** Reconciles one bounded batch of expired shipping claims without starting a transaction. */
public interface ClaimCleanup {
    void cleanup();
}

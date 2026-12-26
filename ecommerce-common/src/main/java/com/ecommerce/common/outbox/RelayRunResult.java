package com.ecommerce.common.outbox;

/** Mutually exclusive outcomes for one fully processed batch. */
public record RelayRunResult(
        int loaded,
        int claimed,
        int sent,
        int retryableFailed,
        int permanentlyFailed,
        int skipped,
        int leaseLost,
        int stateUpdateErrors) {

    public RelayRunResult {
        if (loaded < 0
                || claimed < 0
                || sent < 0
                || retryableFailed < 0
                || permanentlyFailed < 0
                || skipped < 0
                || leaseLost < 0
                || stateUpdateErrors < 0
                || loaded != (long) claimed + skipped
                || claimed
                        != (long) sent
                                + retryableFailed
                                + permanentlyFailed
                                + leaseLost
                                + stateUpdateErrors) {
            throw new IllegalArgumentException("Inconsistent outbox relay batch counts");
        }
    }

    public boolean hasActivity() {
        return claimed > 0;
    }
}

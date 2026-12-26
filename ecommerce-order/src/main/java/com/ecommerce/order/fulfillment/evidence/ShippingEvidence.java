package com.ecommerce.order.fulfillment.evidence;

/**
 * Reconciles shipping claims against logistics and warehouse evidence.
 *
 * <p>Uses the caller's transaction, if any. Reconciliation can confirm or delete a claim and cancel
 * an unshipped warehouse order. A local rollback cannot undo a remote cancellation. Unavailable
 * evidence propagates as an exception.
 */
public interface ShippingEvidence {
    /** Checks for any shipping evidence and may reconcile expired claims. */
    boolean reconcileClaimsAndCheckShipping(Long orderId);

    /** Reconciles other expired claims and excludes the supplied shipping number. */
    boolean reconcileClaimsAndCheckOtherShipping(Long orderId, String shippingNo);

    /** Checks expired and confirmed managed claims, returning the number of rows released. */
    int releaseExpired(Long orderId);
}

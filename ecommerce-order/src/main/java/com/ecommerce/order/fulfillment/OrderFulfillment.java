package com.ecommerce.order.fulfillment;

public interface OrderFulfillment {
    interface Events {
        void dispatched(Long orderId, boolean wholeOrder);

        void delivered(Long orderId, boolean wholeOrder);
    }

    interface Claims {
        void claim(Long orderId, String shippingNo, Long shippingId, boolean managed);

        void confirm(Long orderId, String shippingNo);

        void releaseUnconfirmed(Long orderId, String shippingNo);

        void releaseCancelled(Long orderId, String shippingNo);

        int releaseExpired(Long orderId);
    }

    interface ClaimCleanup {
        void cleanup();
    }
}

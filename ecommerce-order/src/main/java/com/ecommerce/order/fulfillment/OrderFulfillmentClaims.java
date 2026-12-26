package com.ecommerce.order.fulfillment;

import com.ecommerce.order.service.AfterSaleService;
import com.ecommerce.order.service.ShippingClaimReaper;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
class OrderFulfillmentClaims implements OrderFulfillment.Claims {
    private final AfterSaleService afterSales;
    private final ShippingClaimReaper reaper;

    @Override
    public void claim(Long orderId, String shippingNo, Long shippingId, boolean managed) {
        afterSales.claimShipping(orderId, shippingNo, shippingId, managed);
    }

    @Override
    public void confirm(Long orderId, String shippingNo) {
        afterSales.confirmShipping(orderId, shippingNo);
    }

    @Override
    public void releaseUnconfirmed(Long orderId, String shippingNo) {
        afterSales.releaseShipping(orderId, shippingNo);
    }

    @Override
    public void releaseCancelled(Long orderId, String shippingNo) {
        afterSales.releaseCancelledShipping(orderId, shippingNo);
    }

    @Override
    public int releaseExpired(Long orderId) {
        return reaper.releaseExpired(orderId);
    }
}

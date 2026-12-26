package com.ecommerce.order.fulfillment;

import lombok.RequiredArgsConstructor;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
class ShippingClaimCleanupJob {
    private final OrderFulfillment.ClaimCleanup claims;

    @Scheduled(fixedDelayString = "${after-sale.shipping-claim-cleanup-ms:60000}")
    public void cleanup() {
        claims.cleanup();
    }
}

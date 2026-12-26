package com.ecommerce.order.fulfillment.evidence;

import com.ecommerce.order.client.LogisticsClient;
import com.ecommerce.order.client.WarehouseShipmentClient;
import com.ecommerce.order.fulfillment.OrderFulfillment;
import com.ecommerce.order.mapper.ShippingClaimMapper;

public final class ShippingEvidenceFixture {
    private ShippingEvidenceFixture() {}

    public static OrderFulfillment.ClaimCleanup cleanup(
            ShippingClaimMapper claims,
            LogisticsClient logistics,
            WarehouseShipmentClient warehouse) {
        return new ShippingEvidenceService(claims, logistics, warehouse);
    }
}

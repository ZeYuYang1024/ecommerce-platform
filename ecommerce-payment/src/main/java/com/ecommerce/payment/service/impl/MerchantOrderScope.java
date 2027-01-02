package com.ecommerce.payment.service.impl;

import com.ecommerce.payment.client.OrderClient;

import java.util.List;

final class MerchantOrderScope {
    private MerchantOrderScope() {}

    static List<String> load(OrderClient orderClient, Long merchantId) {
        try {
            var response = orderClient.listOrderNosByMerchant(merchantId);
            if (response == null || response.getCode() != 200 || response.getData() == null) {
                return List.of();
            }
            return response.getData();
        } catch (Exception e) {
            return List.of();
        }
    }
}

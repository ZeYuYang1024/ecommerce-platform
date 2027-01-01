package com.ecommerce.payment.client;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class OrderClientFallbackTest {
    @Test
    void listOrderNosByMerchantReportsUnavailableWithoutData() {
        OrderClient fallback = new OrderClientFallback().create(new IllegalStateException());

        var response = fallback.listOrderNosByMerchant(2001L);

        assertThat(response.getCode()).isEqualTo(503);
        assertThat(response.getMessage()).isEqualTo("order service unavailable");
        assertThat(response.getData()).isNull();
    }
}

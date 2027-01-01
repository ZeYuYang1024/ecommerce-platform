package com.ecommerce.payment.service.impl;

import com.ecommerce.common.result.Result;
import com.ecommerce.payment.client.OrderClient;
import com.ecommerce.payment.client.OrderClientFallback;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class MerchantOrderScopeTest {
    private final OrderClient orderClient = mock(OrderClient.class);

    static Stream<Result<List<String>>> emptyResponses() {
        return Stream.of(null, Result.ok(), Result.ok(List.of()));
    }

    @ParameterizedTest
    @MethodSource("emptyResponses")
    void returnsEmptyScopeForMissingOrders(Result<List<String>> response) {
        when(orderClient.listOrderNosByMerchant(2001L)).thenReturn(response);

        assertThat(MerchantOrderScope.load(orderClient, 2001L)).isEmpty();
        verify(orderClient).listOrderNosByMerchant(2001L);
    }

    @Test
    void returnsEmptyScopeOnOrderClientFallback() {
        OrderClient fallback = new OrderClientFallback().create(new IllegalStateException());

        assertThat(MerchantOrderScope.load(fallback, 2001L)).isEmpty();
    }

    @Test
    void returnsEmptyScopeOnClientException() {
        when(orderClient.listOrderNosByMerchant(2001L)).thenThrow(new IllegalStateException());

        assertThat(MerchantOrderScope.load(orderClient, 2001L)).isEmpty();
        verify(orderClient).listOrderNosByMerchant(2001L);
    }
}

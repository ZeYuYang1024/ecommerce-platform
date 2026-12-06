package com.ecommerce.auth.consumer;

import com.ecommerce.auth.common.AuthErrorCode;
import com.ecommerce.auth.service.impl.MerchantAccountProvisioningService;
import com.ecommerce.common.dto.MerchantApprovedMessage;
import com.ecommerce.common.result.BusinessException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class MerchantApprovedConsumerTest {

    @Mock private MerchantAccountProvisioningService provisioningService;
    @InjectMocks private MerchantApprovedConsumer consumer;

    @Test
    void provisionsMerchantAccountOnEveryDelivery() {
        var message = new MerchantApprovedMessage(2001L, "Test merchant");

        consumer.onMessage(message);
        consumer.onMessage(message);

        verify(provisioningService, times(2)).provision(2001L);
    }

    @Test
    void propagatesProvisioningFailureForRedelivery() {
        BusinessException failure = new BusinessException(AuthErrorCode.ROLE_NOT_FOUND);
        when(provisioningService.provision(2001L)).thenThrow(failure);

        assertThatThrownBy(() -> consumer.onMessage(new MerchantApprovedMessage(2001L, "Test merchant")))
                .isSameAs(failure);
    }
}

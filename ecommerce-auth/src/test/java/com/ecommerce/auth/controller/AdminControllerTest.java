package com.ecommerce.auth.controller;

import com.ecommerce.auth.client.MerchantStatsClient;
import com.ecommerce.auth.client.ProductStatsClient;
import com.ecommerce.auth.common.AuthErrorCode;
import com.ecommerce.auth.mapper.UserMapper;
import com.ecommerce.auth.service.impl.MerchantAccountProvisioningService;
import com.ecommerce.common.dto.CreateMerchantAccountRequest;
import com.ecommerce.common.dto.MerchantAccountVO;
import com.ecommerce.common.result.BusinessException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AdminControllerTest {

    @Mock private UserMapper userMapper;
    @Mock private MerchantAccountProvisioningService provisioningService;
    @Mock private MerchantStatsClient merchantStatsClient;
    @Mock private ProductStatsClient productStatsClient;

    private AdminController controller;

    @BeforeEach
    void setUp() {
        controller = new AdminController(userMapper, provisioningService, merchantStatsClient, productStatsClient);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void createMerchantAccountReturnsProvisioningResult(boolean created) {
        MerchantAccountVO account = new MerchantAccountVO();
        account.setUsername("m_2001");
        account.setCreated(created);
        when(provisioningService.provision(2001L)).thenReturn(account);

        var result = controller.createMerchantAccount(request(2001L));

        assertThat(result.getCode()).isEqualTo(200);
        assertThat(result.getData()).isEqualTo(account);
    }

    @Test
    void createMerchantAccountFailsWithoutMerchantRole() {
        BusinessException failure = new BusinessException(AuthErrorCode.ROLE_NOT_FOUND);
        when(provisioningService.provision(2001L)).thenThrow(failure);

        assertThatThrownBy(() -> controller.createMerchantAccount(request(2001L)))
                .isSameAs(failure);
    }

    private CreateMerchantAccountRequest request(Long merchantId) {
        CreateMerchantAccountRequest request = new CreateMerchantAccountRequest();
        request.setMerchantId(merchantId);
        return request;
    }
}

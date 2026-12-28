package com.ecommerce.product.controller;

import com.ecommerce.common.config.JacksonConfig;
import com.ecommerce.product.service.BrandService;
import com.ecommerce.product.service.ProductService;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ValueConstants;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class MerchantSpuProviderTest {

    @Test
    void requiresMerchantIdOnInternalGet() throws Exception {
        var method = ProductController.class.getMethod("getSpuIdsByMerchant", Long.class);
        assertThat(ProductController.class.getAnnotation(RequestMapping.class).value()).containsExactly("/api/v1");
        assertThat(method.getAnnotation(GetMapping.class).value()).containsExactly("/internal/spu-ids");
        var param = method.getParameters()[0].getAnnotation(RequestParam.class);
        assertThat(param.value()).isEqualTo("merchantId");
        assertThat(param.required()).isTrue();
        assertThat(param.defaultValue()).isEqualTo(ValueConstants.DEFAULT_NONE);
    }

    @Test
    void publishesExactEnvelopeWithStringIds() throws Exception {
        var service = mock(ProductService.class);
        when(service.getSpuIdsByMerchant(42L)).thenReturn(List.of(101L, 9007199254740993L));
        var controller = new ProductController(service, mock(BrandService.class));
        var response = controller.getSpuIdsByMerchant(42L);
        verify(service).getSpuIdsByMerchant(42L);

        try (var context = new AnnotationConfigApplicationContext(JacksonConfig.class);
             var sample = getClass().getResourceAsStream("/contracts/merchant-spu-ids-v1.json")) {
            var mapper = context.getBean(JsonMapper.class);
            assertThat(mapper.readTree(mapper.writeValueAsBytes(response))).isEqualTo(mapper.readTree(sample));
        }
    }
}

package com.ecommerce.order.client;

import com.ecommerce.common.config.JacksonConfig;
import com.ecommerce.common.result.Result;
import com.ecommerce.order.mapper.OrderItemMapper;
import com.ecommerce.order.query.scope.OrderMerchantScope;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ValueConstants;
import tools.jackson.databind.json.JsonMapper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.when;

class MerchantSpuConsumerTest {

    @Test
    void requiresMerchantIdOnInternalGet() throws Exception {
        var method = ProductSpuClient.class.getMethod("getSpuIdsByMerchant", Long.class);
        assertThat(method.getAnnotation(GetMapping.class).value()).containsExactly("/api/v1/internal/spu-ids");
        var param = method.getParameters()[0].getAnnotation(RequestParam.class);
        assertThat(param.value()).isEqualTo("merchantId");
        assertThat(param.required()).isTrue();
        assertThat(param.defaultValue()).isEqualTo(ValueConstants.DEFAULT_NONE);
    }

    @Test
    void acceptsDecodedIdsOnlyForSuccess() throws Exception {
        var sample = Path.of(System.getProperty("basedir", "."), "..", "ecommerce-product",
                "src/test/resources/contracts/merchant-spu-ids-v1.json");
        var method = ProductSpuClient.class.getMethod("getSpuIdsByMerchant", Long.class);
        try (var context = new AnnotationConfigApplicationContext(JacksonConfig.class)) {
            var mapper = context.getBean(JsonMapper.class);
            var type = mapper.constructType(method.getGenericReturnType());
            Result<List<Long>> response = mapper.readValue(Files.readAllBytes(sample), type);
            assertThat(response.getCode()).isEqualTo(200);
            assertThat(response.getData()).containsExactly(101L, 9007199254740993L);

            var client = mock(ProductSpuClient.class);
            when(client.getSpuIdsByMerchant(42L)).thenReturn(response);
            var scope = new OrderMerchantScope(mock(OrderItemMapper.class), client);
            assertThat(scope.loadMerchantSpuIds(42L)).containsExactly(101L, 9007199254740993L);
            response.setCode(500);
            assertThat(scope.loadMerchantSpuIds(42L)).isEmpty();
            verify(client, times(2)).getSpuIdsByMerchant(42L);
        }
    }
}

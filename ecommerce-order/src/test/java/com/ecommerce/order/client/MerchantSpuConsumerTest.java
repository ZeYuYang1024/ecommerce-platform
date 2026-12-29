package com.ecommerce.order.client;

import com.ecommerce.common.config.JacksonConfig;
import com.ecommerce.common.result.Result;
import com.ecommerce.order.mapper.OrderItemMapper;
import com.ecommerce.order.query.scope.OrderMerchantScope;
import feign.Feign;
import feign.Request;
import feign.Response;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.openfeign.support.SpringMvcContract;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ValueConstants;
import tools.jackson.databind.node.ObjectNode;
import tools.jackson.databind.json.JsonMapper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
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

    @Test
    void requestsEachMerchantOnceAndRejectsIdsOnBusinessFailure() throws Exception {
        var sample = Path.of(System.getProperty("basedir", "."), "..", "ecommerce-product",
                "src/test/resources/contracts/merchant-spu-ids-v1.json");
        byte[] success = Files.readAllBytes(sample);
        var requests = new ArrayList<Request>();
        var decoded = new ArrayList<Result<List<Long>>>();
        try (var context = new AnnotationConfigApplicationContext(JacksonConfig.class)) {
            var mapper = context.getBean(JsonMapper.class);
            var failure = (ObjectNode) mapper.readTree(success);
            failure.put("code", 500);
            byte[] failureBody = mapper.writeValueAsBytes(failure);
            var client = Feign.builder()
                    .contract(new SpringMvcContract())
                    .client((request, options) -> {
                        requests.add(request);
                        return Response.builder().request(request).status(200).reason("OK")
                                .body(requests.size() == 1 ? success : failureBody).build();
                    })
                    .decoder((response, type) -> {
                        Result<List<Long>> result = mapper.readValue(response.body().asInputStream(),
                                mapper.constructType(type));
                        decoded.add(result);
                        return result;
                    })
                    .target(ProductSpuClient.class, "http://product");
            var scope = new OrderMerchantScope(mock(OrderItemMapper.class), client);

            var accepted = scope.loadMerchantSpuIds(42L);
            var rejected = scope.loadMerchantSpuIds(73L);

            assertThat(requests).extracting(Request::url).containsExactly(
                    "http://product/api/v1/internal/spu-ids?merchantId=42",
                    "http://product/api/v1/internal/spu-ids?merchantId=73");
            assertThat(requests).allSatisfy(request -> {
                assertThat(request.httpMethod()).isEqualTo(Request.HttpMethod.GET);
                assertThat(request.body()).isNull();
            });
            assertThat(decoded).extracting(Result::getCode).containsExactly(200, 500);
            assertThat(decoded).allSatisfy(result ->
                    assertThat(result.getData()).containsExactly(101L, 9007199254740993L));
            assertThat(accepted).containsExactly(101L, 9007199254740993L);
            assertThat(rejected).isEmpty();
        }
    }
}

package com.ecommerce.order.client;

import com.ecommerce.common.config.JacksonConfig;
import com.ecommerce.common.dto.SkuBatchVO;
import com.ecommerce.common.result.Result;
import feign.Feign;
import feign.Request;
import feign.Response;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.openfeign.support.SpringMvcContract;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

class SkuBatchConsumerTest {
    @Test
    void requestsBothIdsOnceAndDecodesSkuDetails() throws Exception {
        var sample = Path.of(System.getProperty("basedir", "."), "..", "ecommerce-product",
                "src/test/resources/contracts/sku-batch-v1.json");
        byte[] body = Files.readAllBytes(sample);
        var requests = new ArrayList<Request>();
        try (var context = new AnnotationConfigApplicationContext(JacksonConfig.class)) {
            var mapper = context.getBean(JsonMapper.class);
            var client = Feign.builder()
                    .contract(new SpringMvcContract())
                    .client((request, options) -> {
                        requests.add(request);
                        return Response.builder().request(request).status(200).reason("OK").body(body).build();
                    })
                    .decoder((response, type) -> mapper.readValue(response.body().asInputStream(),
                            mapper.constructType(type)))
                    .target(ProductSpuClient.class, "http://product");

            Result<List<SkuBatchVO>> result = client.batchQuerySkus(List.of(9007199254740993L, 9007199254740995L));
            assertThat(requests).singleElement().satisfies(request -> {
                assertThat(request.httpMethod()).isEqualTo(Request.HttpMethod.GET);
                assertThat(request.url()).isEqualTo(
                        "http://product/api/v1/internal/products/skus/batch?ids=9007199254740993&ids=9007199254740995");
            });
            assertThat(result.getCode()).isEqualTo(200);
            assertThat(result.getMessage()).isEqualTo("success");
            assertThat(result.getData()).hasSize(2).hasOnlyElementsOfType(SkuBatchVO.class)
                    .extracting(SkuBatchVO::getSkuId, SkuBatchVO::getSkuName, SkuBatchVO::getSpec,
                            SkuBatchVO::getSpuId, SkuBatchVO::getSpuName, SkuBatchVO::getPrice,
                            SkuBatchVO::getImage, SkuBatchVO::getMerchantId, SkuBatchVO::getSpuStatus)
                    .containsExactlyInAnyOrder(
                            tuple(9007199254740993L, "蓝杯", "蓝色", 9007199254740997L, "水杯",
                                    new BigDecimal("12.34"), "/cup.png", 9007199254741001L, 1),
                            tuple(9007199254740995L, "茶壶套装", null, 9007199254740999L, "茶壶",
                                    new BigDecimal("56.78"), "/pot.png", 9007199254741003L, 0));
        }
    }
}

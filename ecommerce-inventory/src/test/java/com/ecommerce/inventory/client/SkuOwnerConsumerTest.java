package com.ecommerce.inventory.client;

import com.ecommerce.common.config.JacksonConfig;
import com.ecommerce.common.dto.SkuOwnerVO;
import com.ecommerce.common.result.Result;
import feign.Feign;
import feign.Request;
import feign.Response;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.openfeign.support.SpringMvcContract;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import tools.jackson.databind.json.JsonMapper;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

class SkuOwnerConsumerTest {
    @Test
    void requestsOnlySkuIdAndDecodesOwner() throws Exception {
        var sample = Path.of(System.getProperty("basedir", "."), "..", "ecommerce-product",
                "src/test/resources/contracts/sku-owner-v1.json");
        byte[] body = Files.readAllBytes(sample);
        try (var context = new AnnotationConfigApplicationContext(JacksonConfig.class)) {
            var mapper = context.getBean(JsonMapper.class);
            var client = Feign.builder()
                    .contract(new SpringMvcContract())
                    .client((request, options) -> {
                        assertThat(request.httpMethod()).isEqualTo(Request.HttpMethod.GET);
                        assertThat(request.url()).isEqualTo(
                                "http://product/api/v1/internal/sku-owner?skuId=9007199254740993");
                        return Response.builder().request(request).status(200).reason("OK").body(body).build();
                    })
                    .decoder((response, type) -> mapper.readValue(response.body().asInputStream(),
                            mapper.constructType(type)))
                    .target(ProductClient.class, "http://product");

            Result<SkuOwnerVO> result = client.querySkuOwner(9007199254740993L);
            assertThat(result.getCode()).isEqualTo(200);
            assertThat(result.getMessage()).isEqualTo("success");
            assertThat(result.getData()).isNotNull();
            assertThat(result.getData().getSkuId()).isEqualTo(9007199254740993L);
            assertThat(result.getData().getSpuId()).isEqualTo(9007199254740995L);
            assertThat(result.getData().getMerchantId()).isEqualTo(9007199254740997L);

            var tree = mapper.readTree(body);
            assertThat(tree.get("code")).isEqualTo(mapper.getNodeFactory().numberNode(200));
            assertThat(tree.get("message").isString()).isTrue();
            for (String key : new String[]{"skuId", "spuId", "merchantId"}) {
                assertThat(tree.at("/data/" + key).isString()).as(key).isTrue();
            }
        }
    }
}

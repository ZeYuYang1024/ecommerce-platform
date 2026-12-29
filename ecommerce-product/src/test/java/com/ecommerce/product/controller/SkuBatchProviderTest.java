package com.ecommerce.product.controller;

import com.ecommerce.common.config.JacksonConfig;
import com.ecommerce.product.entity.Sku;
import com.ecommerce.product.entity.Spu;
import com.ecommerce.product.service.BrandService;
import com.ecommerce.product.service.ProductService;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.json.JsonMapper;

import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class SkuBatchProviderTest {
    @Test
    void publishesSkusWithTheirOwnSpuDetails() throws Exception {
        var cup = new Sku();
        cup.setId(9007199254740993L);
        cup.setName("蓝杯");
        cup.setSpec("蓝色");
        cup.setPrice(new BigDecimal("12.34"));
        cup.setImage("/cup.png");
        cup.setSpuId(9007199254740997L);
        var pot = new Sku();
        pot.setId(9007199254740995L);
        pot.setName("茶壶套装");
        pot.setPrice(new BigDecimal("56.78"));
        pot.setImage("/pot.png");
        pot.setSpuId(9007199254740999L);

        var cups = new Spu();
        cups.setId(cup.getSpuId());
        cups.setName("水杯");
        cups.setMerchantId(9007199254741001L);
        cups.setStatus(1);
        var pots = new Spu();
        pots.setId(pot.getSpuId());
        pots.setName("茶壶");
        pots.setMerchantId(9007199254741003L);
        pots.setStatus(0);

        var service = mock(ProductService.class);
        var skuIds = List.of(cup.getId(), pot.getId());
        var spuIds = List.of(cups.getId(), pots.getId());
        when(service.getSkusByIds(skuIds)).thenReturn(List.of(cup, pot));
        when(service.getSpusByIds(spuIds)).thenReturn(List.of(pots, cups));

        try (var context = new AnnotationConfigApplicationContext(JacksonConfig.class);
             var sample = getClass().getResourceAsStream("/contracts/sku-batch-v1.json")) {
            var mapper = context.getBean(JsonMapper.class);
            var mvc = MockMvcBuilders.standaloneSetup(new ProductController(service, mock(BrandService.class)))
                    .setMessageConverters(new JacksonJsonHttpMessageConverter(mapper)).build();
            var body = mvc.perform(get("/api/v1/internal/products/skus/batch")
                            .queryParam("ids", "9007199254740993", "9007199254740995"))
                    .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
            verify(service).getSkusByIds(skuIds);
            verify(service).getSpusByIds(spuIds);
            verifyNoMoreInteractions(service);

            var reader = mapper.reader().with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);
            var actual = bySkuId(reader.readTree(body));
            assertThat(actual.get("9007199254740993").path("spec").stringValue()).isEqualTo("蓝色");
            assertThat(actual.get("9007199254740995").has("spec")).isFalse();
            assertThat(actual).isEqualTo(bySkuId(reader.readTree(sample)));
        }
    }

    private static Map<String, JsonNode> bySkuId(JsonNode result) {
        assertThat(result.size()).isEqualTo(3);
        assertThat(result.path("code").isIntegralNumber()).isTrue();
        assertThat(result.path("code").longValue()).isEqualTo(200);
        assertThat(result.path("message").stringValue()).isEqualTo("success");
        var data = result.path("data");
        assertThat(data.isArray()).isTrue();
        assertThat(data.size()).isEqualTo(2);
        Map<String, JsonNode> rows = new HashMap<>();
        for (var row : data) {
            for (var field : List.of("skuId", "spuId", "merchantId")) {
                assertThat(row.path(field).isString()).as(field).isTrue();
            }
            assertThat(row.path("price").isNumber()).isTrue();
            assertThat(row.path("spuStatus").isIntegralNumber()).isTrue();
            rows.put(row.get("skuId").stringValue(), row);
        }
        assertThat(rows).containsOnlyKeys("9007199254740993", "9007199254740995");
        return rows;
    }
}

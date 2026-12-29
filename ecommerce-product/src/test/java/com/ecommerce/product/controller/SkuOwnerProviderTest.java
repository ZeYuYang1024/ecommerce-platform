package com.ecommerce.product.controller;

import com.ecommerce.common.config.JacksonConfig;
import com.ecommerce.product.entity.Sku;
import com.ecommerce.product.entity.Spu;
import com.ecommerce.product.service.BrandService;
import com.ecommerce.product.service.ProductService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class SkuOwnerProviderTest {
    private static final String PATH = "/api/v1/internal/sku-owner";
    private static final long SKU = 9007199254740993L;
    private static final long SPU = 9007199254740995L;
    private static final long MERCHANT = 9007199254740997L;

    private final ProductService service = mock(ProductService.class);
    private JsonMapper mapper;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        try (var context = new AnnotationConfigApplicationContext(JacksonConfig.class)) {
            mapper = context.getBean(JsonMapper.class);
        }
        mvc = MockMvcBuilders.standaloneSetup(new ProductController(service, mock(BrandService.class)))
                .setMessageConverters(new JacksonJsonHttpMessageConverter(mapper)).build();
    }

    @Test
    void publishesOwnerWithStringIds() throws Exception {
        var sku = new Sku();
        sku.setId(SKU);
        sku.setSpuId(SPU);
        var spu = new Spu();
        spu.setId(SPU);
        spu.setMerchantId(MERCHANT);
        when(service.getSkusByIds(List.of(SKU))).thenReturn(List.of(sku));
        when(service.getSpuById(SPU)).thenReturn(spu);

        var body = mvc.perform(get(PATH).param("skuId", Long.toString(SKU)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        verify(service).getSkusByIds(List.of(SKU));
        verify(service).getSpuById(SPU);
        verifyNoMoreInteractions(service);

        var actual = mapper.readTree(body);
        try (var sample = getClass().getResourceAsStream("/contracts/sku-owner-v1.json")) {
            assertThat(actual).isEqualTo(mapper.readTree(sample));
        }
        assertThat(actual.get("code")).isEqualTo(mapper.getNodeFactory().numberNode(200));
        assertThat(actual.get("message").stringValue()).isEqualTo("success");
        assertThat(actual.at("/data/skuId").stringValue()).isEqualTo(Long.toString(SKU));
        assertThat(actual.at("/data/spuId").stringValue()).isEqualTo(Long.toString(SPU));
        assertThat(actual.at("/data/merchantId").stringValue()).isEqualTo(Long.toString(MERCHANT));
    }

    @Test
    void rejectsMissingSkuIdBeforeLookup() throws Exception {
        mvc.perform(get(PATH)).andExpect(status().isBadRequest());
        verifyNoInteractions(service);
    }

    @Test
    void missingSkuOmitsDataAndSkipsSpuLookup() throws Exception {
        when(service.getSkusByIds(List.of(SKU))).thenReturn(List.of());
        var body = mvc.perform(get(PATH).param("skuId", Long.toString(SKU)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        assertThat(mapper.readTree(body)).isEqualTo(mapper.readTree("""
                {"code":200,"message":"success"}
                """));
        verify(service).getSkusByIds(List.of(SKU));
        verifyNoMoreInteractions(service);
    }
}

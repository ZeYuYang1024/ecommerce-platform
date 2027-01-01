package com.ecommerce.product.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.MybatisSqlSessionFactoryBuilder;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ecommerce.common.dto.ProductCreatedMessage;
import com.ecommerce.common.dto.ProductSearchSyncMessage;
import com.ecommerce.common.result.BusinessException;
import com.ecommerce.common.result.Result;
import com.ecommerce.product.client.MerchantSalesClient;
import com.ecommerce.product.common.ProductErrorCode;
import com.ecommerce.product.controller.ProductController;
import com.ecommerce.product.dto.request.CreateProductRequest;
import com.ecommerce.product.dto.response.ProductDetailVO;
import com.ecommerce.product.dto.response.SpuVO;
import com.ecommerce.product.entity.Category;
import com.ecommerce.product.entity.Sku;
import com.ecommerce.product.entity.Spu;
import com.ecommerce.product.mapper.CategoryMapper;
import com.ecommerce.product.mapper.SkuMapper;
import com.ecommerce.product.mapper.SpuMapper;
import com.ecommerce.product.service.BrandService;
import com.ecommerce.common.outbox.OutboxService;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class ProductServiceImplTest {

    @Mock private SpuMapper spuMapper;
    @Mock private SkuMapper skuMapper;
    @Mock private CategoryMapper categoryMapper;
    @Mock private RocketMQTemplate rocketMQTemplate;
    @Mock private OutboxService outboxService;
    @Mock private MerchantSalesClient merchantSales;
    @InjectMocks private ProductServiceImpl productService;

    private Spu spu;
    private Sku sku;

    @BeforeEach
    void setUp() {
        spu = new Spu();
        spu.setId(1L);
        spu.setName("测试商品");
        spu.setCategoryId(10L);
        spu.setBrandId(20L);
        spu.setDescription("商品描述");
        spu.setMainImage("main.jpg");
        spu.setImages("[\"img1.jpg\",\"img2.jpg\"]");
        spu.setDetail("<p>详情</p>");
        spu.setStatus(1);
        spu.setAvgRating(new BigDecimal("4.5"));
        spu.setReviewCount(100);
        spu.setCreatedAt(java.time.LocalDateTime.now());

        sku = new Sku();
        sku.setId(100L);
        sku.setSpuId(1L);
        sku.setName("测试SKU");
        sku.setSpec("{\"color\":\"red\"}");
        sku.setPrice(new BigDecimal("99.00"));
        sku.setOriginalPrice(new BigDecimal("129.00"));
        sku.setImage("sku.jpg");
    }

    @Test
    void closedMerchantIsBlockedBeforeCatalogUnpublishEvent() {
        spu.setMerchantId(42L);
        when(merchantSales.isSelling(42L)).thenReturn(Result.ok(false));
        when(spuMapper.selectById(1L)).thenReturn(spu);
        when(spuMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(spu);
        when(spuMapper.selectBatchIds(List.of(1L))).thenReturn(List.of(spu));

        assertThatThrownBy(() -> productService.getPublishedProductDetail(1L)).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> productService.updateStatus(1L, 1)).isInstanceOf(BusinessException.class);
        assertThat(productService.getSpusByIds(List.of(1L))).singleElement()
                .extracting(Spu::getStatus).isEqualTo(0);
        verify(spuMapper, never()).updateById(any(Spu.class));
    }

    @Nested
    class SpuTests {

        @Test
        void spuPage_shouldReturnPagedResults() {
            Page<Spu> page = new Page<>(1, 10);
            page.setRecords(Collections.singletonList(spu));
            page.setTotal(1);
            when(spuMapper.selectPage(any(Page.class), any(LambdaQueryWrapper.class))).thenReturn(page);

            Page<Spu> result = productService.spuPage(1, 10, null, null, null);

            assertThat(result.getTotal()).isEqualTo(1);
            assertThat(result.getRecords()).hasSize(1);
            verify(spuMapper).selectPage(any(Page.class), any(LambdaQueryWrapper.class));
        }

        @Test
        void spuPage_shouldFilterByCategoryAndStatus() {
            when(spuMapper.selectPage(any(Page.class), any(LambdaQueryWrapper.class)))
                    .thenReturn(new Page<>(1, 10));

            productService.spuPage(1, 10, 10L, 1, null);

            verify(spuMapper).selectPage(any(Page.class), any(LambdaQueryWrapper.class));
        }

        @Test
        void getSpuById_shouldReturnSpu_whenFound() {
            when(spuMapper.selectById(1L)).thenReturn(spu);

            Spu result = productService.getSpuById(1L);

            assertThat(result.getId()).isEqualTo(1L);
            assertThat(result.getName()).isEqualTo("测试商品");
        }

        @Test
        void getSpuById_shouldThrow_whenNotFound() {
            when(spuMapper.selectById(999L)).thenReturn(null);

            assertThatThrownBy(() -> productService.getSpuById(999L))
                    .isInstanceOf(BusinessException.class)
                    .extracting(e -> ((BusinessException) e).getErrorCode().getCode())
                    .isEqualTo(ProductErrorCode.PRODUCT_NOT_FOUND.getCode());
        }

        @Test
        void getProductDetail_shouldReturnDetailWithSkus() {
            when(spuMapper.selectById(1L)).thenReturn(spu);
            when(skuMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(Collections.singletonList(sku));

            ProductDetailVO result = productService.getProductDetail(1L);

            assertThat(result.getSpu()).isNotNull();
            assertThat(result.getSpu().getName()).isEqualTo("测试商品");
            assertThat(result.getSkus()).hasSize(1);
            assertThat(result.getSkus().get(0).getName()).isEqualTo("测试SKU");
        }

        @Test
        void getPublishedProductDetail_shouldRejectOffSaleProduct() {
            spu.setStatus(0);
            when(spuMapper.selectById(1L)).thenReturn(spu);

            assertThatThrownBy(() -> productService.getPublishedProductDetail(1L))
                    .isInstanceOf(BusinessException.class)
                    .extracting(e -> ((BusinessException) e).getErrorCode().getCode())
                    .isEqualTo(ProductErrorCode.PRODUCT_NOT_FOUND.getCode());
            verify(skuMapper, never()).selectList(any(LambdaQueryWrapper.class));
        }

        @Test
        void getPublishedProductDetail_shouldKeepProductFormattingAndRemoveUnsafeMarkup() {
            spu.setDetail("<p>详情 <strong>参数</strong></p><script>unsafe</script>"
                    + "<img src=\"/api/v1/files/photo/content\" onerror=\"unsafe()\">"
                    + "<a href=\"javascript:unsafe()\">链接</a>");
            when(spuMapper.selectById(1L)).thenReturn(spu);
            when(skuMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(sku));

            assertThat(productService.getPublishedProductDetail(1L).getSpu().getDetail())
                    .contains("<strong>参数</strong>", "src=\"/api/v1/files/photo/content\"")
                    .doesNotContain("script", "unsafe", "onerror");
        }

        @ParameterizedTest
        @ValueSource(strings = {"50.00", "0"})
        void createProduct_shouldInsertSpuAndSkus(String price) {
            CreateProductRequest request = new CreateProductRequest();
            CreateProductRequest.SpuRequest spuReq = new CreateProductRequest.SpuRequest();
            spuReq.setName("新品");
            spuReq.setCategoryId(1L);
            request.setSpu(spuReq);

            CreateProductRequest.SkuRequest skuReq = new CreateProductRequest.SkuRequest();
            skuReq.setName("新SKU");
            skuReq.setPrice(price);
            CreateProductRequest.SkuRequest second = new CreateProductRequest.SkuRequest();
            second.setName("第二款");
            second.setPrice("88.00");
            request.setSkus(List.of(skuReq, second));

            long spuId = 5_000_000_001L;
            long firstId = 6_000_000_002L;
            long secondId = 7_000_000_003L;
            when(spuMapper.insert(any(Spu.class))).thenAnswer(call -> {
                call.getArgument(0, Spu.class).setId(spuId);
                return 1;
            });
            when(skuMapper.insert(any(Sku.class))).thenAnswer(call -> {
                Sku inserted = call.getArgument(0);
                inserted.setId("新SKU".equals(inserted.getName()) ? firstId : secondId);
                return 1;
            });

            Spu result = productService.createProduct(request);

            assertThat(result.getName()).isEqualTo("新品");
            assertThat(result.getId()).isEqualTo(spuId);
            verify(spuMapper).insert(any(Spu.class));
            ArgumentCaptor<Sku> captor = ArgumentCaptor.forClass(Sku.class);
            verify(skuMapper, times(2)).insert(captor.capture());
            assertThat(captor.getAllValues())
                    .extracting(Sku::getName, Sku::getSpuId, Sku::getId)
                    .containsExactlyInAnyOrder(tuple("新SKU", spuId, firstId), tuple("第二款", spuId, secondId));
            assertThat(captor.getAllValues()).filteredOn(item -> "新SKU".equals(item.getName()))
                    .singleElement().satisfies(item -> assertThat(item.getPrice()).isEqualByComparingTo(price));
            verifyProductCreatedEvents(spuId, firstId, secondId);
        }

        private void verifyProductCreatedEvents(long spuId, Long... skuIds) {
            ArgumentCaptor<String> types = ArgumentCaptor.forClass(String.class);
            ArgumentCaptor<String> keys = ArgumentCaptor.forClass(String.class);
            ArgumentCaptor<Object> payloads = ArgumentCaptor.forClass(Object.class);
            verify(outboxService, times(skuIds.length)).enqueue(
                    types.capture(), keys.capture(), eq("product-created"), payloads.capture());

            assertThat(types.getAllValues()).containsOnly("product");
            assertThat(keys.getAllValues()).containsOnly(Long.toString(spuId));
            assertThat(payloads.getAllValues()).allSatisfy(payload ->
                    assertThat(payload).isInstanceOfSatisfying(ProductCreatedMessage.class,
                            message -> assertThat(message.getSpuId()).isEqualTo(spuId)));
            assertThat(payloads.getAllValues())
                    .extracting(payload -> ((ProductCreatedMessage) payload).getSkuId())
                    .containsExactlyInAnyOrder(skuIds);
        }

        @ParameterizedTest
        @NullSource
        @ValueSource(longs = 88L)
        void createProduct_shouldRejectNegativeSkuSalePrice(Long merchantId) {
            CreateProductRequest.SpuRequest spuRequest = new CreateProductRequest.SpuRequest();
            spuRequest.setName("新品");
            spuRequest.setCategoryId(1L);
            CreateProductRequest.SkuRequest skuRequest = new CreateProductRequest.SkuRequest();
            skuRequest.setName("新SKU");
            skuRequest.setPrice("-0.01");
            CreateProductRequest request = new CreateProductRequest();
            request.setSpu(spuRequest);
            request.setSkus(List.of(skuRequest));

            assertThatThrownBy(() -> productService.createProduct(request, merchantId))
                    .isInstanceOfSatisfying(BusinessException.class, error -> {
                        assertThat(error.getErrorCode().getCode()).isEqualTo(ProductErrorCode.INVALID_PRICE_FORMAT.getCode());
                        assertThat(error).hasMessage("SKU 售价不能为负数");
                    });

            verifyNoInteractions(skuMapper, outboxService);
        }

        @Test
        void createProduct_shouldNormalizePresignedMainImageBeforePersisting() {
            CreateProductRequest request = new CreateProductRequest();
            CreateProductRequest.SpuRequest spuReq = new CreateProductRequest.SpuRequest();
            spuReq.setName("new product");
            spuReq.setCategoryId(1L);
            spuReq.setMainImage("http://localhost:9000/ecommerce/2055572987490471936.avif?X-Amz-Algorithm=AWS4-HMAC-SHA256&X-Amz-Expires=604800");
            request.setSpu(spuReq);

            when(spuMapper.insert(any(Spu.class))).thenReturn(1);

            productService.createProduct(request);

            ArgumentCaptor<Spu> captor = ArgumentCaptor.forClass(Spu.class);
            verify(spuMapper).insert(captor.capture());
            assertThat(captor.getValue().getMainImage()).isEqualTo("2055572987490471936.avif");
        }

        @Test
        void createProduct_shouldWorkWithoutSkus() {
            CreateProductRequest request = new CreateProductRequest();
            CreateProductRequest.SpuRequest spuReq = new CreateProductRequest.SpuRequest();
            spuReq.setName("无SKU商品");
            request.setSpu(spuReq);

            when(spuMapper.insert(any(Spu.class))).thenReturn(1);

            Spu result = productService.createProduct(request);

            assertThat(result.getName()).isEqualTo("无SKU商品");
            verify(skuMapper, never()).insert(any(Sku.class));
        }

        @Test
        void updateSpu_shouldUpdate() {
            when(spuMapper.updateById(any(Spu.class))).thenReturn(1);

            Spu result = productService.updateSpu(spu);

            assertThat(result.getId()).isEqualTo(1L);
            verify(spuMapper).updateById(spu);
        }

        @Test
        void updateSpu_shouldNormalizePresignedMainImageBeforePersisting() {
            Spu updating = new Spu();
            updating.setId(1L);
            updating.setMainImage("http://localhost:9000/ecommerce/2055572987490471936.avif?X-Amz-Algorithm=AWS4-HMAC-SHA256&X-Amz-Expires=604800");
            when(spuMapper.updateById(any(Spu.class))).thenReturn(1);

            productService.updateSpu(updating);

            ArgumentCaptor<Spu> captor = ArgumentCaptor.forClass(Spu.class);
            verify(spuMapper).updateById(captor.capture());
            assertThat(captor.getValue().getMainImage()).isEqualTo("2055572987490471936.avif");
        }

        @Test
        void updateProduct_shouldUpdateExistingSkuAndInitializeNewSku() {
            CreateProductRequest.SkuRequest existingRequest = new CreateProductRequest.SkuRequest();
            existingRequest.setId(100L);
            existingRequest.setName("更新后的 SKU");
            existingRequest.setPrice("109.00");

            CreateProductRequest.SkuRequest newRequest = new CreateProductRequest.SkuRequest();
            newRequest.setName("新增 SKU");
            newRequest.setPrice("0");

            long spuId = 8_000_000_004L;
            long newId = 9_000_000_005L;
            spu.setId(spuId);
            sku.setSpuId(spuId);
            when(spuMapper.updateById(any(Spu.class))).thenReturn(1);
            when(skuMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(sku));
            when(skuMapper.insert(any(Sku.class))).thenAnswer(call -> {
                call.getArgument(0, Sku.class).setId(newId);
                return 1;
            });

            productService.updateProduct(spu, List.of(existingRequest, newRequest));

            assertThat(sku.getName()).isEqualTo("更新后的 SKU");
            assertThat(sku.getPrice()).isEqualByComparingTo("109.00");
            verify(skuMapper).updateById(sku);
            ArgumentCaptor<Sku> captor = ArgumentCaptor.forClass(Sku.class);
            verify(skuMapper).insert(captor.capture());
            assertThat(captor.getValue().getName()).isEqualTo("新增 SKU");
            assertThat(captor.getValue().getSpuId()).isEqualTo(spuId);
            assertThat(captor.getValue().getId()).isEqualTo(newId);
            assertThat(captor.getValue().getPrice()).isEqualByComparingTo("0");
            verify(skuMapper, never()).deleteById(100L);
            verifyProductCreatedEvents(spuId, newId);
        }

        @ParameterizedTest
        @NullSource
        @ValueSource(longs = 100L)
        void updateProduct_shouldRejectNegativeSkuSalePrice(Long skuId) {
            CreateProductRequest.SkuRequest request = new CreateProductRequest.SkuRequest();
            request.setId(skuId);
            request.setPrice("-0.01");
            when(skuMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(sku));

            assertThatThrownBy(() -> productService.updateProduct(spu, List.of(request)))
                    .isInstanceOfSatisfying(BusinessException.class, error -> {
                        assertThat(error.getErrorCode().getCode()).isEqualTo(ProductErrorCode.INVALID_PRICE_FORMAT.getCode());
                        assertThat(error).hasMessage("SKU 售价不能为负数");
                    });

            verify(skuMapper).selectList(any(LambdaQueryWrapper.class));
            verifyNoMoreInteractions(skuMapper);
            verifyNoInteractions(outboxService);
        }

        @ParameterizedTest
        @CsvSource(textBlock = """
                '', 129.00, 129.00
                ', "originalPrice": null', 0.00,
                ', "originalPrice": "159.00"', 129.00, 159.00
                ', "originalPrice": "0"', 129.00, 0.00
                """)
        void updateProduct_shouldPersistOriginalPriceFromHttp(String priceField, BigDecimal previous, BigDecimal expected)
                throws Exception {
            JdbcDataSource dataSource = new JdbcDataSource();
            dataSource.setURL("jdbc:h2:mem:product_sku_original_price");
            MybatisConfiguration configuration = new MybatisConfiguration();
            configuration.setEnvironment(new Environment("test", new JdbcTransactionFactory(), dataSource));
            configuration.setMapUnderscoreToCamelCase(true);
            configuration.addMapper(SkuMapper.class);

            try (SqlSession session = new MybatisSqlSessionFactoryBuilder().build(configuration).openSession()) {
                try (var statement = session.getConnection().createStatement()) {
                    statement.execute("""
                            CREATE TABLE sku (
                                id BIGINT PRIMARY KEY, spu_id BIGINT NOT NULL, name VARCHAR(256) NOT NULL,
                                spec VARCHAR(256), price DECIMAL(10, 2) NOT NULL, original_price DECIMAL(10, 2),
                                image VARCHAR(512), created_at TIMESTAMP, updated_at TIMESTAMP, deleted INT NOT NULL
                            )
                            """);
                }
                SkuMapper mappedSkuMapper = session.getMapper(SkuMapper.class);
                sku.setDeleted(0);
                sku.setOriginalPrice(previous);
                mappedSkuMapper.insert(sku);
                ProductServiceImpl service = new ProductServiceImpl(
                        categoryMapper, spuMapper, mappedSkuMapper, outboxService, merchantSales);
                var mvc = MockMvcBuilders.standaloneSetup(new ProductController(service, mock(BrandService.class))).build();
                mvc.perform(put("/api/v1/admin/products/1")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("""
                                        {"name": "测试商品", "categoryId": "10",
                                         "skus": [{"id": "100", "price": "0"%s}]}
                                        """.formatted(priceField)))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.code").value(200));

                Sku saved = mappedSkuMapper.selectById(sku.getId());
                assertThat(saved.getPrice()).isEqualByComparingTo("0");
                assertThat(saved.getOriginalPrice()).isEqualTo(expected);
                verify(outboxService).enqueue("product", "1", "product-search-sync",
                        new ProductSearchSyncMessage(1L, ProductSearchSyncMessage.Action.UPSERT));
            }
        }

        @Test
        void updateProduct_shouldLogicallyDeleteRemovedSkus() {
            when(spuMapper.updateById(any(Spu.class))).thenReturn(1);
            when(skuMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(sku));

            productService.updateProduct(spu, List.of());

            verify(skuMapper).deleteById(100L);
        }

        @Test
        void updateStatus_shouldUpdateStatus() {
            when(spuMapper.selectById(1L)).thenReturn(spu);
            when(spuMapper.updateById(any(Spu.class))).thenReturn(1);

            productService.updateStatus(1L, 0);

            ArgumentCaptor<Spu> captor = ArgumentCaptor.forClass(Spu.class);
            verify(spuMapper).updateById(captor.capture());
            assertThat(captor.getValue().getStatus()).isEqualTo(0);
        }

        @Test
        void updateStatus_shouldThrow_whenSpuNotFound() {
            when(spuMapper.selectById(999L)).thenReturn(null);

            assertThatThrownBy(() -> productService.updateStatus(999L, 0))
                    .isInstanceOf(BusinessException.class);
        }

        @Test
        void deleteSpu_shouldDelete() {
            when(spuMapper.deleteById(1L)).thenReturn(1);

            productService.deleteSpu(1L);

            verify(spuMapper).deleteById(1L);
        }

        @Test
        void toSpuVO_shouldMapAllFields() {
            SpuVO vo = productService.toSpuVO(spu);

            assertThat(vo.getId()).isEqualTo(1L);
            assertThat(vo.getName()).isEqualTo("测试商品");
            assertThat(vo.getCategoryId()).isEqualTo(10L);
            assertThat(vo.getBrandId()).isEqualTo(20L);
            assertThat(vo.getDescription()).isEqualTo("商品描述");
            assertThat(vo.getMainImage()).isEqualTo("main.jpg");
            assertThat(vo.getImages()).isEqualTo("[\"img1.jpg\",\"img2.jpg\"]");
            assertThat(vo.getDetail()).isEqualTo("<p>详情</p>");
            assertThat(vo.getStatus()).isEqualTo(1);
            assertThat(vo.getAvgRating()).isEqualTo(new BigDecimal("4.5"));
            assertThat(vo.getReviewCount()).isEqualTo(100);
        }

        @Test
        void toSpuVO_shouldNormalizeLegacyPresignedMainImage() {
            spu.setMainImage("http://localhost:9000/ecommerce/2055572987490471936.avif?X-Amz-Algorithm=AWS4-HMAC-SHA256&X-Amz-Expires=604800");

            SpuVO vo = productService.toSpuVO(spu);

            assertThat(vo.getMainImage()).isEqualTo("2055572987490471936.avif");
        }
    }

    @Nested
    class CategoryTests {

        @Test
        void categoryTree_shouldReturnRootsOnly() {
            Category root1 = new Category();
            root1.setId(1L); root1.setName("服装"); root1.setParentId(0L); root1.setSort(1);
            Category root2 = new Category();
            root2.setId(2L); root2.setName("电子"); root2.setParentId(0L); root2.setSort(2);
            Category child = new Category();
            child.setId(3L); child.setName("手机"); child.setParentId(2L); child.setSort(1);

            when(categoryMapper.selectList(any(LambdaQueryWrapper.class)))
                    .thenReturn(Arrays.asList(root1, root2, child));

            List<Category> result = productService.categoryTree();

            assertThat(result).hasSize(2);
            assertThat(result).extracting(Category::getName).containsExactly("服装", "电子");
        }

        @Test
        void categoryList_shouldDeriveDepthsForPreviouslyIncorrectRows() {
            Category root = new Category();
            root.setId(1L);
            root.setParentId(0L);
            root.setLevel(1);
            Category child = new Category();
            child.setId(2L);
            child.setParentId(1L);
            child.setLevel(2);
            Category grandchild = new Category();
            grandchild.setId(3L);
            grandchild.setParentId(2L);
            grandchild.setLevel(2);
            when(categoryMapper.selectList(any(LambdaQueryWrapper.class)))
                    .thenReturn(List.of(root, child, grandchild));

            List<Category> result = productService.categoryList();

            assertThat(result).extracting(Category::getLevel).containsExactly(1, 2, 3);
        }

        @Test
        void categoryTree_shouldReturnEmpty_whenNoData() {
            when(categoryMapper.selectList(any(LambdaQueryWrapper.class)))
                    .thenReturn(Collections.emptyList());

            List<Category> result = productService.categoryTree();

            assertThat(result).isEmpty();
        }

        @Test
        void createCategory_shouldInsert() {
            Category cat = new Category();
            cat.setName("新分类");
            when(categoryMapper.insert(any(Category.class))).thenReturn(1);

            Category result = productService.createCategory(cat);

            assertThat(result.getName()).isEqualTo("新分类");
            assertThat(result.getLevel()).isEqualTo(1);
            assertThat(result.getSort()).isEqualTo(0);
            verify(categoryMapper).insert(cat);
        }

        @Test
        void updateCategory_shouldUpdate() {
            Category cat = new Category();
            cat.setId(1L); cat.setName("更新分类");
            Category existing = new Category();
            existing.setId(1L);
            existing.setParentId(0L);
            when(categoryMapper.selectById(1L)).thenReturn(existing);
            when(categoryMapper.updateById(cat)).thenReturn(1);

            Category result = productService.updateCategory(cat);

            assertThat(result.getName()).isEqualTo("更新分类");
        }

        @Test
        void createCategory_shouldRejectMissingParent() {
            Category category = new Category();
            category.setName("子分类");
            category.setParentId(99L);

            assertThatThrownBy(() -> productService.createCategory(category))
                    .isInstanceOf(BusinessException.class)
                    .extracting(e -> ((BusinessException) e).getErrorCode().getCode())
                    .isEqualTo(ProductErrorCode.CATEGORY_PARENT_INVALID.getCode());
            verify(categoryMapper, never()).insert(any(Category.class));
        }

        @Test
        void updateCategory_shouldRejectSelfAsParent() {
            Category existing = new Category();
            existing.setId(1L);
            existing.setParentId(0L);
            when(categoryMapper.selectById(1L)).thenReturn(existing);
            Category update = new Category();
            update.setId(1L);
            update.setParentId(1L);

            assertThatThrownBy(() -> productService.updateCategory(update))
                    .isInstanceOf(BusinessException.class)
                    .extracting(e -> ((BusinessException) e).getErrorCode().getCode())
                    .isEqualTo(ProductErrorCode.CATEGORY_PARENT_INVALID.getCode());
            verify(categoryMapper, never()).updateById(any(Category.class));
        }

        @Test
        void updateCategory_shouldRejectDescendantAsParent() {
            Category existing = new Category();
            existing.setId(1L);
            existing.setParentId(0L);
            Category descendant = new Category();
            descendant.setId(3L);
            descendant.setParentId(2L);
            Category intermediate = new Category();
            intermediate.setId(2L);
            intermediate.setParentId(1L);
            when(categoryMapper.selectById(1L)).thenReturn(existing);
            when(categoryMapper.selectList(any(LambdaQueryWrapper.class)))
                    .thenReturn(List.of(existing, intermediate, descendant));
            Category update = new Category();
            update.setId(1L);
            update.setParentId(3L);

            assertThatThrownBy(() -> productService.updateCategory(update))
                    .isInstanceOf(BusinessException.class)
                    .extracting(e -> ((BusinessException) e).getErrorCode().getCode())
                    .isEqualTo(ProductErrorCode.CATEGORY_PARENT_INVALID.getCode());
            verify(categoryMapper, never()).updateById(any(Category.class));
        }

        @Test
        void deleteCategory_shouldDelete() {
            when(categoryMapper.selectCount(any(LambdaQueryWrapper.class))).thenReturn(0L);
            when(spuMapper.selectCount(any(LambdaQueryWrapper.class))).thenReturn(0L);
            when(categoryMapper.deleteById(1L)).thenReturn(1);

            productService.deleteCategory(1L);

            verify(categoryMapper).deleteById(1L);
        }

        @Test
        void deleteCategory_shouldRejectCategoryWithChildren() {
            when(categoryMapper.selectCount(any(LambdaQueryWrapper.class))).thenReturn(1L);

            assertThatThrownBy(() -> productService.deleteCategory(1L))
                    .isInstanceOf(BusinessException.class)
                    .extracting(e -> ((BusinessException) e).getErrorCode().getCode())
                    .isEqualTo(ProductErrorCode.CATEGORY_IN_USE.getCode());
            verify(categoryMapper, never()).deleteById(1L);
        }

        @Test
        void deleteCategory_shouldRejectCategoryWithProducts() {
            when(categoryMapper.selectCount(any(LambdaQueryWrapper.class))).thenReturn(0L);
            when(spuMapper.selectCount(any(LambdaQueryWrapper.class))).thenReturn(2L);

            assertThatThrownBy(() -> productService.deleteCategory(1L))
                    .isInstanceOf(BusinessException.class)
                    .extracting(e -> ((BusinessException) e).getErrorCode().getCode())
                    .isEqualTo(ProductErrorCode.CATEGORY_IN_USE.getCode());
            verify(categoryMapper, never()).deleteById(1L);
        }
    }

    @Nested
    class SkuTests {

        @Test
        void getSkusBySpuId_shouldReturnSkus() {
            when(skuMapper.selectList(any(LambdaQueryWrapper.class)))
                    .thenReturn(Collections.singletonList(sku));

            List<Sku> result = productService.getSkusBySpuId(1L);

            assertThat(result).hasSize(1);
            assertThat(result.get(0).getSpuId()).isEqualTo(1L);
        }

        @Test
        void getSkusBySpuId_shouldReturnEmpty_whenNoSkus() {
            when(skuMapper.selectList(any(LambdaQueryWrapper.class)))
                    .thenReturn(Collections.emptyList());

            List<Sku> result = productService.getSkusBySpuId(1L);

            assertThat(result).isEmpty();
        }
    }

    @Nested
    class BoundaryTests {

        @Test
        void spuPage_shouldHandleEmptyKeyword() {
            when(spuMapper.selectPage(any(Page.class), any(LambdaQueryWrapper.class)))
                    .thenReturn(new Page<>(1, 10));

            // empty string should not cause issues
            assertThatCode(() -> productService.spuPage(1, 10, null, 1, ""))
                    .doesNotThrowAnyException();
        }

        @Test
        void spuPage_shouldHandleSpecialCharsInKeyword() {
            when(spuMapper.selectPage(any(Page.class), any(LambdaQueryWrapper.class)))
                    .thenReturn(new Page<>(1, 10));

            assertThatCode(() -> productService.spuPage(1, 10, null, 1, "测试%_\\"))
                    .doesNotThrowAnyException();
        }

        @Test
        void spuPage_shouldHandleBoundaryPagination() {
            when(spuMapper.selectPage(any(Page.class), any(LambdaQueryWrapper.class)))
                    .thenReturn(new Page<>(1, 100));

            // large page size boundary
            Page<Spu> result = productService.spuPage(1, 100, null, null, null);

            assertThat(result).isNotNull();
        }

        @Test
        void createProduct_shouldHandleEmptySkuList() {
            CreateProductRequest request = new CreateProductRequest();
            CreateProductRequest.SpuRequest spuReq = new CreateProductRequest.SpuRequest();
            spuReq.setName("商品");
            request.setSpu(spuReq);
            request.setSkus(Collections.emptyList());

            when(spuMapper.insert(any(Spu.class))).thenReturn(1);

            Spu result = productService.createProduct(request);

            assertThat(result.getName()).isEqualTo("商品");
            verify(skuMapper, never()).insert(any(Sku.class));
        }

        @Test
        void createProduct_shouldHandleSkuWithNullPrice() {
            CreateProductRequest request = new CreateProductRequest();
            CreateProductRequest.SpuRequest spuReq = new CreateProductRequest.SpuRequest();
            spuReq.setName("商品");
            request.setSpu(spuReq);

            CreateProductRequest.SkuRequest skuReq = new CreateProductRequest.SkuRequest();
            skuReq.setName("免费SKU");
            skuReq.setPrice(null);
            request.setSkus(Collections.singletonList(skuReq));

            when(spuMapper.insert(any(Spu.class))).thenReturn(1);
            when(skuMapper.insert(any(Sku.class))).thenReturn(1);

            assertThatCode(() -> productService.createProduct(request)).doesNotThrowAnyException();
        }

        @Test
        void toSpuVO_shouldHandleNullFields() {
            Spu minimal = new Spu();
            minimal.setId(1L);
            minimal.setName(null);
            minimal.setCategoryId(null);
            minimal.setAvgRating(null);
            minimal.setReviewCount(null);
            minimal.setImages(null);
            minimal.setDetail(null);

            SpuVO vo = productService.toSpuVO(minimal);

            assertThat(vo.getId()).isEqualTo(1L);
            assertThat(vo.getName()).isNull();
            assertThat(vo.getCategoryId()).isNull();
            assertThat(vo.getAvgRating()).isNull();
            assertThat(vo.getReviewCount()).isNull();
            assertThat(vo.getImages()).isNull();
            assertThat(vo.getDetail()).isNull();
        }

        @Test
        void toSpuVO_shouldNotLeakDeletedField() {
            SpuVO vo = productService.toSpuVO(spu);

            // verify SpuVO does NOT expose the BaseEntity.deleted field
            assertThat(vo.getClass().getDeclaredFields())
                    .noneMatch(f -> f.getName().equals("deleted"));
        }

        @Test
        void categoryTree_shouldHandleSingleRootNoChildren() {
            Category root = new Category();
            root.setId(1L); root.setName("唯一分类"); root.setParentId(0L); root.setSort(1);
            when(categoryMapper.selectList(any(LambdaQueryWrapper.class)))
                    .thenReturn(Collections.singletonList(root));

            List<Category> result = productService.categoryTree();

            assertThat(result).hasSize(1);
            assertThat(result.get(0).getName()).isEqualTo("唯一分类");
        }

        @Test
        void categoryTree_shouldHandleNullParentId() {
            Category root = new Category();
            root.setId(1L); root.setName("分类"); root.setParentId(null); root.setSort(1);
            when(categoryMapper.selectList(any(LambdaQueryWrapper.class)))
                    .thenReturn(Collections.singletonList(root));

            List<Category> result = productService.categoryTree();

            assertThat(result).hasSize(1);
        }

        @Test
        void createCategory_shouldDefaultLevelAndSort_whenNull() {
            Category cat = new Category();
            cat.setName("新分类");
            cat.setLevel(null);
            cat.setSort(null);
            when(categoryMapper.insert(any(Category.class))).thenReturn(1);

            Category result = productService.createCategory(cat);

            assertThat(result.getLevel()).isEqualTo(1);
            assertThat(result.getSort()).isEqualTo(0);
        }

        @Test
        void createCategory_shouldDeriveRootLevelAndPreserveSort() {
            Category cat = new Category();
            cat.setName("二级分类");
            cat.setLevel(2);
            cat.setSort(5);
            when(categoryMapper.insert(any(Category.class))).thenReturn(1);

            Category result = productService.createCategory(cat);

            assertThat(result.getLevel()).isEqualTo(1);
            assertThat(result.getSort()).isEqualTo(5);
        }

        @Test
        void createCategory_shouldDeriveLevelFromParentHierarchy() {
            Category root = new Category();
            root.setId(10L);
            root.setParentId(0L);
            when(categoryMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(root));

            Category child = new Category();
            child.setName("子分类");
            child.setParentId(10L);
            child.setLevel(99);
            assertThat(productService.createCategory(child).getLevel()).isEqualTo(2);

            Category existingChild = new Category();
            existingChild.setId(11L);
            existingChild.setParentId(10L);
            when(categoryMapper.selectList(any(LambdaQueryWrapper.class)))
                    .thenReturn(List.of(root, existingChild));
            Category grandchild = new Category();
            grandchild.setName("三级分类");
            grandchild.setParentId(11L);

            assertThat(productService.createCategory(grandchild).getLevel()).isEqualTo(3);
        }

        @Test
        void updateCategory_shouldNormalizeLevelsForItsSubtree() {
            Category root = new Category();
            root.setId(1L);
            root.setParentId(0L);
            root.setLevel(2);
            Category child = new Category();
            child.setId(2L);
            child.setParentId(1L);
            child.setLevel(1);
            when(categoryMapper.selectById(1L)).thenReturn(root);
            when(categoryMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(List.of(root, child));
            when(categoryMapper.updateById(any(Category.class))).thenReturn(1);

            Category update = new Category();
            update.setId(1L);
            update.setParentId(0L);
            productService.updateCategory(update);

            assertThat(update.getLevel()).isEqualTo(1);
            verify(categoryMapper, times(2)).updateById(any(Category.class));
        }

        @Test
        void updateStatus_shouldWork_whenAlreadySameStatus() {
            spu.setStatus(0);
            when(spuMapper.selectById(1L)).thenReturn(spu);
            when(spuMapper.updateById(any(Spu.class))).thenReturn(1);

            assertThatCode(() -> productService.updateStatus(1L, 0))
                    .doesNotThrowAnyException();
        }

        @Test
        void updateStatus_shouldHandleBoundaryStatusValues() {
            when(spuMapper.selectById(1L)).thenReturn(spu);
            when(spuMapper.updateById(any(Spu.class))).thenReturn(1);

            // status=-1 (edge case)
            assertThatCode(() -> productService.updateStatus(1L, -1))
                    .doesNotThrowAnyException();
        }

        @Test
        void getProductDetail_shouldHandleNoSkus() {
            when(spuMapper.selectById(1L)).thenReturn(spu);
            when(skuMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(Collections.emptyList());

            ProductDetailVO result = productService.getProductDetail(1L);

            assertThat(result.getSpu()).isNotNull();
            assertThat(result.getSkus()).isEmpty();
        }

        @Test
        void toSpuVO_shouldSetMinMaxPrice() {
            List<Sku> skus = new java.util.ArrayList<>();
            Sku s1 = new Sku();
            s1.setPrice(new java.math.BigDecimal("10.00"));
            Sku s2 = new Sku();
            s2.setPrice(new java.math.BigDecimal("50.00"));
            skus.add(s1); skus.add(s2);
            when(skuMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(skus);

            SpuVO vo = productService.toSpuVO(spu);
            assertThat(vo.getMinPrice()).isEqualByComparingTo("10.00");
            assertThat(vo.getMaxPrice()).isEqualByComparingTo("50.00");
        }

        @Test
        void toSpuVO_shouldHandleSingleSku() {
            List<Sku> skus = new java.util.ArrayList<>();
            Sku s1 = new Sku();
            s1.setPrice(new java.math.BigDecimal("99.99"));
            skus.add(s1);
            when(skuMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(skus);

            SpuVO vo = productService.toSpuVO(spu);
            assertThat(vo.getMinPrice()).isEqualByComparingTo("99.99");
            assertThat(vo.getMaxPrice()).isEqualByComparingTo("99.99");
        }

        @Test
        void toSpuVO_shouldHandleEmptySkus() {
            when(skuMapper.selectList(any(LambdaQueryWrapper.class)))
                    .thenReturn(java.util.Collections.emptyList());
            SpuVO vo = productService.toSpuVO(spu);
            assertThat(vo.getMinPrice()).isNull();
            assertThat(vo.getMaxPrice()).isNull();
        }

        @Test
        void toSpuVO_shouldHandleNullSkuPrice() {
            List<Sku> skus = new java.util.ArrayList<>();
            Sku s1 = new Sku();
            s1.setPrice(null);
            skus.add(s1);
            when(skuMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(skus);
            SpuVO vo = productService.toSpuVO(spu);
            assertThat(vo.getMinPrice()).isNull();
        }

        @Test
        void countAll_shouldReturnCount() {
            when(spuMapper.selectCount(any(LambdaQueryWrapper.class))).thenReturn(42L);
            assertThat(productService.countAll()).isEqualTo(42L);
        }

        @Test
        void countAll_shouldReturnZero() {
            when(spuMapper.selectCount(any(LambdaQueryWrapper.class))).thenReturn(0L);
            assertThat(productService.countAll()).isEqualTo(0L);
        }

        @Test
        void spuPageByMerchant_shouldFilterByMerchantId() {
            when(spuMapper.selectPage(any(Page.class), any(LambdaQueryWrapper.class)))
                    .thenReturn(new Page<>(1, 10));
            var result = productService.spuPageByMerchant(1, 10, null, null, null, 100L);
            assertThat(result).isNotNull();
        }

        @Test
        void spuPageByMerchant_shouldIncludeCategoryAndStatusFilter() {
            when(spuMapper.selectPage(any(Page.class), any(LambdaQueryWrapper.class)))
                    .thenReturn(new Page<>(1, 10));
            var result = productService.spuPageByMerchant(1, 10, 1L, 1, "test", 100L);
            assertThat(result).isNotNull();
        }

        @Test
        void spuPageByMerchant_shouldHandleNullCategoryAndKeyword() {
            when(spuMapper.selectPage(any(Page.class), any(LambdaQueryWrapper.class)))
                    .thenReturn(new Page<>(1, 10, 0));
            var result = productService.spuPageByMerchant(1, 10, null, null, null, 100L);
            assertThat(result.getTotal()).isEqualTo(0);
        }
    }
}

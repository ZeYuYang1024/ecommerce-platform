package com.ecommerce.product.controller;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ecommerce.common.result.BusinessException;
import com.ecommerce.common.result.Result;
import com.ecommerce.product.common.ProductErrorCode;
import com.ecommerce.product.dto.request.CreateProductRequest;
import com.ecommerce.product.dto.request.UpdateStatusRequest;
import com.ecommerce.product.dto.request.UpdateProductRequest;
import com.ecommerce.product.dto.response.ProductDetailVO;
import com.ecommerce.common.dto.ProductStatsVO;
import com.ecommerce.common.dto.RecommendationProduct;
import com.ecommerce.common.dto.SkuBatchVO;
import com.ecommerce.common.dto.SkuOwnerVO;
import com.ecommerce.product.dto.response.SpuVO;
import com.ecommerce.product.entity.Sku;
import com.ecommerce.product.entity.Spu;
import com.ecommerce.product.entity.Brand;
import com.ecommerce.product.service.BrandService;
import com.ecommerce.product.service.ProductService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/api/v1")
public class ProductController {

    private final ProductService productService;
    private final BrandService brandService;

    public ProductController(ProductService productService, BrandService brandService) {
        this.productService = productService;
        this.brandService = brandService;
    }

    @GetMapping("/products")
    public Result<Page<SpuVO>> list(@RequestParam(name = "page", defaultValue = "1") int page,
                                     @RequestParam(name = "size", defaultValue = "10") int size,
                                     @RequestParam(name = "categoryId", required = false) Long categoryId,
                                     @RequestParam(name = "keyword", required = false) String keyword) {
        Page<Spu> result = productService.spuPage(page, size, categoryId, 1, keyword);
        List<SpuVO> vos = result.getRecords().stream().map(productService::toSpuVO).collect(Collectors.toList());
        Page<SpuVO> voPage = new Page<>(result.getCurrent(), result.getSize(), result.getTotal());
        voPage.setRecords(vos);
        return Result.ok(voPage);
    }

    @GetMapping("/admin/products")
    public Result<Page<SpuVO>> adminList(@RequestParam(name = "page", defaultValue = "1") int page,
                                          @RequestParam(name = "size", defaultValue = "10") int size,
                                          @RequestParam(name = "categoryId", required = false) Long categoryId,
                                          @RequestParam(name = "status", required = false) Integer status,
                                          @RequestParam(name = "keyword", required = false) String keyword,
                                          @RequestHeader(value = "X-User-Type", defaultValue = "super_admin") String userType,
                                          @RequestHeader(value = "X-Merchant-Id", required = false) Long merchantId) {
        Page<Spu> result;
        if ("merchant".equals(userType) && merchantId != null) {
            result = productService.spuPageByMerchant(page, size, categoryId, status, keyword, merchantId);
        } else {
            result = productService.spuPage(page, size, categoryId, status, keyword);
        }
        List<SpuVO> vos = result.getRecords().stream().map(productService::toSpuVO).collect(Collectors.toList());
        Page<SpuVO> voPage = new Page<>(result.getCurrent(), result.getSize(), result.getTotal());
        voPage.setRecords(vos);
        return Result.ok(voPage);
    }

    @GetMapping("/admin/merchant/products")
    public Result<Page<SpuVO>> merchantList(@RequestParam(name = "page", defaultValue = "1") int page,
                                            @RequestParam(name = "size", defaultValue = "10") int size,
                                            @RequestParam(name = "categoryId", required = false) Long categoryId,
                                            @RequestParam(name = "status", required = false) Integer status,
                                            @RequestParam(name = "keyword", required = false) String keyword,
                                            @RequestHeader("X-Merchant-Id") Long merchantId) {
        return adminList(page, size, categoryId, status, keyword, "merchant", merchantId);
    }

    @GetMapping("/products/{id}")
    public Result<ProductDetailVO> detail(@PathVariable Long id) {
        return Result.ok(productService.getPublishedProductDetail(id));
    }

    @GetMapping("/admin/products/{id}")
    public Result<ProductDetailVO> adminDetail(@PathVariable Long id) {
        return Result.ok(productService.getProductDetail(id));
    }

    @GetMapping("/internal/products/{id}")
    public Result<ProductDetailVO> internalDetail(@PathVariable Long id) {
        return Result.ok(productService.getProductDetail(id));
    }

    @GetMapping("/admin/merchant/products/{id}")
    public Result<ProductDetailVO> merchantDetail(@PathVariable Long id,
                                                  @RequestHeader("X-Merchant-Id") Long merchantId) {
        requireMerchantOwnedSpu(id, merchantId);
        return Result.ok(productService.getProductDetail(id));
    }

    @GetMapping("/admin/products/brand-options")
    public Result<List<Brand>> brandOptions(
            @RequestParam(required = false) String keyword,
            @RequestHeader(value = "X-Merchant-Id", required = false) Long merchantId,
            @RequestHeader(value = "X-User-Type", defaultValue = "super_admin") String userType) {
        if ("merchant".equals(userType)) requireMerchantId(merchantId);
        return Result.ok(brandService.listSelectable("merchant".equals(userType) ? merchantId : null, keyword));
    }

    @GetMapping("/admin/merchant/products/brand-options")
    public Result<List<Brand>> merchantBrandOptions(@RequestParam(required = false) String keyword,
                                                    @RequestHeader("X-Merchant-Id") Long merchantId) {
        return brandOptions(keyword, merchantId, "merchant");
    }

    @PostMapping("/admin/products")
    public Result<Spu> create(@Valid @RequestBody CreateProductRequest request,
                               @RequestHeader(value = "X-Merchant-Id", required = false) Long merchantId,
                               @RequestHeader(value = "X-User-Type", defaultValue = "super_admin") String userType) {
        if ("merchant".equals(userType)) {
            requireMerchantId(merchantId);
            if (request.getSpu().getBrandId() != null) {
                brandService.validateMerchantBrandSelectable(merchantId, request.getSpu().getBrandId());
            }
        } else if (request.getSpu().getBrandId() != null) {
            brandService.validateMerchantBrandSelectable(null, request.getSpu().getBrandId());
        }
        Spu spu = productService.createProduct(request,
                "merchant".equals(userType) ? merchantId : null);
        return Result.ok(spu);
    }

    @PostMapping("/admin/merchant/products")
    public Result<Spu> merchantCreate(@Valid @RequestBody CreateProductRequest request,
                                      @RequestHeader("X-Merchant-Id") Long merchantId) {
        return create(request, merchantId, "merchant");
    }

    @PutMapping("/admin/products/{id}")
    public Result<Spu> update(@PathVariable Long id,
                              @Valid @RequestBody UpdateProductRequest request,
                              @RequestHeader(value = "X-User-Type", defaultValue = "super_admin") String userType,
                              @RequestHeader(value = "X-Merchant-Id", required = false) Long merchantId) {
        Spu spu = new Spu();
        spu.setName(request.getName());
        spu.setCategoryId(request.getCategoryId());
        spu.setBrandId(request.getBrandId());
        spu.setDescription(request.getDescription());
        spu.setMainImage(request.getMainImage());
        spu.setImages(request.getImages());
        spu.setDetail(request.getDetail());
        boolean merchant = "merchant".equals(userType);
        Spu existing = merchant ? requireMerchantOwnedSpu(id, merchantId)
                : spu.getBrandId() != null ? productService.getSpuById(id) : null;
        if (spu.getBrandId() != null && request.isClearBrand()) {
            throw new BusinessException(ProductErrorCode.BRAND_FORBIDDEN);
        }
        if (spu.getBrandId() != null && !java.util.Objects.equals(existing.getBrandId(), spu.getBrandId())) {
            brandService.validateMerchantBrandSelectable(merchant ? existing.getMerchantId() : null, spu.getBrandId());
        }
        if (merchant) spu.setMerchantId(existing.getMerchantId());
        spu.setId(id);
        return Result.ok(request.isClearBrand() ? productService.updateProduct(spu, request.getSkus(), true)
                : productService.updateProduct(spu, request.getSkus()));
    }

    @PutMapping("/admin/merchant/products/{id}")
    public Result<Spu> merchantUpdate(@PathVariable Long id,
                                      @Valid @RequestBody UpdateProductRequest request,
                                      @RequestHeader("X-Merchant-Id") Long merchantId) {
        return update(id, request, "merchant", merchantId);
    }

    @PutMapping("/admin/products/{id}/status")
    public Result<Void> updateStatus(@PathVariable Long id,
                                     @Valid @RequestBody UpdateStatusRequest request,
                                     @RequestHeader(value = "X-User-Type", defaultValue = "super_admin") String userType,
                                     @RequestHeader(value = "X-Merchant-Id", required = false) Long merchantId) {
        if ("merchant".equals(userType)) {
            requireMerchantOwnedSpu(id, merchantId);
        }
        productService.updateStatus(id, request.getStatus());
        return Result.ok();
    }

    @PutMapping("/admin/merchant/products/{id}/status")
    public Result<Void> merchantUpdateStatus(@PathVariable Long id,
                                             @Valid @RequestBody UpdateStatusRequest request,
                                             @RequestHeader("X-Merchant-Id") Long merchantId) {
        return updateStatus(id, request, "merchant", merchantId);
    }

    @DeleteMapping("/admin/products/{id}")
    public Result<Void> delete(@PathVariable Long id,
                               @RequestHeader(value = "X-User-Type", defaultValue = "super_admin") String userType,
                               @RequestHeader(value = "X-Merchant-Id", required = false) Long merchantId) {
        if ("merchant".equals(userType)) {
            requireMerchantOwnedSpu(id, merchantId);
        }
        productService.deleteSpu(id);
        return Result.ok();
    }

    @DeleteMapping("/admin/merchant/products/{id}")
    public Result<Void> merchantDelete(@PathVariable Long id,
                                       @RequestHeader("X-Merchant-Id") Long merchantId) {
        return delete(id, "merchant", merchantId);
    }

    @GetMapping("/internal/spu-ids")
    public Result<List<Long>> getSpuIdsByMerchant(@RequestParam("merchantId") Long merchantId) {
        return Result.ok(productService.getSpuIdsByMerchant(merchantId));
    }

    @GetMapping("/internal/sku-ids")
    public Result<List<Long>> getSkuIdsByMerchant(@RequestParam("merchantId") Long merchantId) {
        return Result.ok(productService.getSkuIdsByMerchant(merchantId));
    }

    @GetMapping("/internal/sku-owner")
    public Result<SkuOwnerVO> getSkuOwner(@RequestParam("skuId") Long skuId) {
        List<Sku> skus = productService.getSkusByIds(List.of(skuId));
        if (skus.isEmpty()) {
            return Result.ok(null);
        }
        Sku sku = skus.get(0);
        Spu spu = productService.getSpuById(sku.getSpuId());
        SkuOwnerVO owner = new SkuOwnerVO();
        owner.setSkuId(sku.getId());
        owner.setSpuId(sku.getSpuId());
        owner.setMerchantId(spu.getMerchantId());
        return Result.ok(owner);
    }

    @GetMapping("/internal/products/skus/{skuId}/selling-merchant")
    public Result<Boolean> isSkuMerchantSelling(@PathVariable Long skuId) {
        return Result.ok(productService.isSkuMerchantSelling(skuId));
    }

    @GetMapping("/internal/products/skus/batch")
    public Result<List<SkuBatchVO>> batchQuerySkus(@RequestParam("ids") List<Long> ids) {
        List<Sku> skus = productService.getSkusByIds(ids);
        if (skus.isEmpty()) return Result.ok(List.of());

        List<Long> spuIds = skus.stream().map(Sku::getSpuId).distinct().collect(Collectors.toList());
        Map<Long, Spu> spuMap = spuIds.isEmpty() ? Map.of() :
                productService.getSpusByIds(spuIds).stream().collect(Collectors.toMap(Spu::getId, Function.identity()));

        List<SkuBatchVO> result = new ArrayList<>();
        for (Sku sku : skus) {
            SkuBatchVO vo = new SkuBatchVO();
            vo.setSkuId(sku.getId());
            vo.setSkuName(sku.getName());
            vo.setSpec(sku.getSpec());
            vo.setSpuId(sku.getSpuId());
            vo.setPrice(sku.getPrice());
            vo.setImage(sku.getImage());
            Spu spu = spuMap.get(sku.getSpuId());
            if (spu != null) {
                vo.setSpuName(spu.getName());
                vo.setSpuStatus(spu.getStatus());
                vo.setMerchantId(spu.getMerchantId());
            }
            result.add(vo);
        }
        return Result.ok(result);
    }

    @PostMapping("/internal/products/recommendation-candidates")
    public Result<List<RecommendationProduct>> recommendationProducts(@RequestBody RecommendationProduct.Query query) {
        if (query.ids() == null || query.categoryIds() == null || query.ids().size() > 100 || query.categoryIds().size() > 3) {
            return Result.fail(400, "Invalid recommendation candidate query");
        }
        return Result.ok(productService.recommendationProducts(query));
    }

    @GetMapping("/admin/products/stats")
    public Result<ProductStatsVO> stats() {
        ProductStatsVO stats = new ProductStatsVO();
        stats.setProductCount(productService.countAll());
        return Result.ok(stats);
    }

    private void requireMerchantId(Long merchantId) {
        if (merchantId == null) {
            throw new BusinessException(ProductErrorCode.PRODUCT_FORBIDDEN);
        }
    }

    private Spu requireMerchantOwnedSpu(Long spuId, Long merchantId) {
        requireMerchantId(merchantId);
        Spu spu = productService.getSpuById(spuId);
        if (!merchantId.equals(spu.getMerchantId())) {
            throw new BusinessException(ProductErrorCode.PRODUCT_FORBIDDEN);
        }
        return spu;
    }
}

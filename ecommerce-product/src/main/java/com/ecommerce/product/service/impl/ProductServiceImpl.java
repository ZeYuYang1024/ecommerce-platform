package com.ecommerce.product.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ecommerce.common.result.BusinessException;
import com.ecommerce.common.util.SnowflakeUtils;
import com.ecommerce.product.common.ProductErrorCode;
import com.ecommerce.product.client.MerchantSalesClient;
import com.ecommerce.product.entity.Category;
import com.ecommerce.product.entity.Sku;
import com.ecommerce.product.entity.Spu;
import com.ecommerce.product.mapper.CategoryMapper;
import com.ecommerce.product.mapper.SkuMapper;
import com.ecommerce.product.mapper.SpuMapper;
import com.ecommerce.product.dto.request.CreateProductRequest;
import com.ecommerce.product.dto.response.ProductDetailVO;
import com.ecommerce.product.dto.response.SkuVO;
import com.ecommerce.product.dto.response.SpuVO;
import com.ecommerce.product.service.ProductService;
import com.ecommerce.common.dto.ProductCreatedMessage;
import com.ecommerce.common.dto.ProductSearchSyncMessage;
import com.ecommerce.common.outbox.OutboxService;
import com.ecommerce.common.dto.RecommendationProduct;
import lombok.extern.slf4j.Slf4j;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.safety.Safelist;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.util.UriComponentsBuilder;

import java.math.BigDecimal;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

@Slf4j
@Service
public class ProductServiceImpl implements ProductService {

    private static final Safelist PRODUCT_DETAIL_HTML = Safelist.relaxed().preserveRelativeLinks(true);

    private final CategoryMapper categoryMapper;
    private final SpuMapper spuMapper;
    private final SkuMapper skuMapper;
    private final OutboxService outboxService;
    private final MerchantSalesClient merchantSales;

    public ProductServiceImpl(CategoryMapper categoryMapper, SpuMapper spuMapper, SkuMapper skuMapper,
                              OutboxService outboxService, MerchantSalesClient merchantSales) {
        this.categoryMapper = categoryMapper;
        this.spuMapper = spuMapper;
        this.skuMapper = skuMapper;
        this.outboxService = outboxService;
        this.merchantSales = merchantSales;
    }

    @Override
    public List<Category> categoryList() {
        List<Category> categories = categoryMapper.selectList(
                new LambdaQueryWrapper<Category>().orderByAsc(Category::getSort));
        Map<Long, Category> categoryMap = categories.stream()
                .collect(Collectors.toMap(Category::getId, category -> category));
        for (Category category : categories) {
            try {
                category.setLevel(categoryDepth(category.getId(), categoryMap));
            } catch (BusinessException invalidTree) {
                log.warn("Unable to derive category depth for categoryId={}", category.getId());
            }
        }
        return categories;
    }

    public List<Category> categoryTree() {
        List<Category> all = categoryList();
        Map<Long, List<Category>> childrenMap = all.stream()
                .filter(c -> c.getParentId() != null && c.getParentId() > 0)
                .collect(Collectors.groupingBy(Category::getParentId));
        for (Category c : all) {
            c.setChildren(childrenMap.getOrDefault(c.getId(), java.util.Collections.emptyList()));
        }
        List<Category> roots = new ArrayList<>();
        for (Category c : all) {
            if (c.getParentId() == null || c.getParentId() == 0) {
                roots.add(c);
            }
        }
        return roots;
    }

    @Override
    @Transactional
    public Category createCategory(Category category) {
        Map<Long, Category> categories = loadCategoryMap();
        validateCategoryParent(null, category.getParentId(), categories);
        int parentDepth = categoryDepth(category.getParentId(), categories);
        category.setId(SnowflakeUtils.nextId());
        category.setLevel(parentDepth + 1);
        if (category.getSort() == null) category.setSort(0);
        categoryMapper.insert(category);
        return category;
    }

    @Override
    @Transactional
    public Category updateCategory(Category category) {
        Category existing = categoryMapper.selectById(category.getId());
        if (existing == null) {
            throw new BusinessException(ProductErrorCode.CATEGORY_NOT_FOUND);
        }
        Map<Long, Category> categories = loadCategoryMap();
        Long parentId = category.getParentId() == null ? existing.getParentId() : category.getParentId();
        validateCategoryParent(category.getId(), parentId, categories);
        int newDepth = categoryDepth(parentId, categories) + 1;
        Map<Long, Integer> subtreeDepths = descendantDepths(category.getId(), categories);

        category.setParentId(parentId);
        category.setLevel(newDepth);
        categoryMapper.updateById(category);
        subtreeDepths.forEach((id, depth) -> {
            Category descendant = categories.get(id);
            descendant.setLevel(newDepth + depth);
            categoryMapper.updateById(descendant);
        });
        return category;
    }

    @Override
    public void deleteCategory(Long id) {
        long childCount = categoryMapper.selectCount(
                new LambdaQueryWrapper<Category>().eq(Category::getParentId, id));
        long productCount = spuMapper.selectCount(
                new LambdaQueryWrapper<Spu>().eq(Spu::getCategoryId, id));
        if (childCount > 0 || productCount > 0) {
            throw new BusinessException(ProductErrorCode.CATEGORY_IN_USE);
        }
        categoryMapper.deleteById(id);
    }

    private Map<Long, Category> loadCategoryMap() {
        return categoryList().stream().collect(Collectors.toMap(Category::getId, category -> category));
    }

    private void validateCategoryParent(Long categoryId, Long parentId, Map<Long, Category> categories) {
        if (parentId == null || parentId == 0) {
            return;
        }
        if (parentId < 0) {
            throw new BusinessException(ProductErrorCode.CATEGORY_PARENT_INVALID);
        }

        java.util.Set<Long> visited = new java.util.HashSet<>();
        Long ancestorId = parentId;
        while (ancestorId != null && ancestorId > 0) {
            if ((categoryId != null && categoryId.equals(ancestorId)) || !visited.add(ancestorId)) {
                throw new BusinessException(ProductErrorCode.CATEGORY_PARENT_INVALID);
            }
            Category ancestor = categories.get(ancestorId);
            if (ancestor == null) {
                throw new BusinessException(ProductErrorCode.CATEGORY_PARENT_INVALID);
            }
            ancestorId = ancestor.getParentId();
        }
        if (ancestorId != null && ancestorId < 0) {
            throw new BusinessException(ProductErrorCode.CATEGORY_PARENT_INVALID);
        }
    }

    private int categoryDepth(Long categoryId, Map<Long, Category> categories) {
        if (categoryId == null || categoryId == 0) return 0;
        int depth = 0;
        java.util.Set<Long> visited = new java.util.HashSet<>();
        Long currentId = categoryId;
        while (currentId != null && currentId > 0) {
            if (!visited.add(currentId)) {
                throw new BusinessException(ProductErrorCode.CATEGORY_PARENT_INVALID);
            }
            Category current = categories.get(currentId);
            if (current == null) {
                throw new BusinessException(ProductErrorCode.CATEGORY_PARENT_INVALID);
            }
            depth++;
            currentId = current.getParentId();
        }
        if (currentId != null && currentId < 0) {
            throw new BusinessException(ProductErrorCode.CATEGORY_PARENT_INVALID);
        }
        return depth;
    }

    private Map<Long, Integer> descendantDepths(Long categoryId, Map<Long, Category> categories) {
        Map<Long, List<Category>> children = categories.values().stream()
                .filter(category -> category.getParentId() != null && category.getParentId() > 0)
                .collect(Collectors.groupingBy(Category::getParentId));
        Map<Long, Integer> depths = new LinkedHashMap<>();
        java.util.ArrayDeque<Map.Entry<Long, Integer>> pending = new java.util.ArrayDeque<>();
        pending.add(Map.entry(categoryId, 0));
        java.util.Set<Long> visited = new java.util.HashSet<>();
        visited.add(categoryId);
        while (!pending.isEmpty()) {
            Map.Entry<Long, Integer> current = pending.removeFirst();
            for (Category child : children.getOrDefault(current.getKey(), List.of())) {
                if (!visited.add(child.getId())) {
                    throw new BusinessException(ProductErrorCode.CATEGORY_PARENT_INVALID);
                }
                int depth = current.getValue() + 1;
                depths.put(child.getId(), depth);
                pending.addLast(Map.entry(child.getId(), depth));
            }
        }
        return depths;
    }

    @Override
    public Page<Spu> spuPage(int page, int size, Long categoryId, Integer status, String keyword) {
        LambdaQueryWrapper<Spu> wrapper = new LambdaQueryWrapper<>();
        if (categoryId != null) {
            List<Long> catIds = collectCategoryIds(categoryId);
            wrapper.in(Spu::getCategoryId, catIds);
        }
        if (status != null) wrapper.eq(Spu::getStatus, status);
        if (keyword != null && !keyword.isEmpty()) wrapper.like(Spu::getName, keyword);
        wrapper.orderByDesc(Spu::getCreatedAt);
        return spuMapper.selectPage(new Page<>(page, size), wrapper);
    }

    public Page<Spu> spuPageByMerchant(int page, int size, Long categoryId, Integer status, String keyword, Long merchantId) {
        LambdaQueryWrapper<Spu> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(Spu::getMerchantId, merchantId);
        if (categoryId != null) {
            List<Long> catIds = collectCategoryIds(categoryId);
            wrapper.in(Spu::getCategoryId, catIds);
        }
        if (status != null) wrapper.eq(Spu::getStatus, status);
        if (keyword != null && !keyword.isEmpty()) wrapper.like(Spu::getName, keyword);
        wrapper.orderByDesc(Spu::getCreatedAt);
        return spuMapper.selectPage(new Page<>(page, size), wrapper);
    }

    private List<Long> collectCategoryIds(Long parentId) {
        List<Long> ids = new java.util.ArrayList<>();
        ids.add(parentId);
        List<Category> all = categoryList();
        collectChildIds(parentId, all, ids, new java.util.HashSet<>());
        return ids;
    }

    private void collectChildIds(Long parentId, List<Category> all, List<Long> result, java.util.Set<Long> visited) {
        if (!visited.add(parentId)) return; // prevent infinite recursion on circular refs
        for (Category c : all) {
            if (parentId.equals(c.getParentId())) {
                result.add(c.getId());
                collectChildIds(c.getId(), all, result, visited);
            }
        }
    }

    @Override
    public List<Spu> getSpusByIds(List<Long> ids) {
        if (ids == null || ids.isEmpty()) return List.of();
        List<Spu> products = spuMapper.selectBatchIds(ids);
        Map<Long, Boolean> selling = new HashMap<>();
        for (Spu spu : products) {
            Long merchantId = spu.getMerchantId();
            if (merchantId != null && Integer.valueOf(1).equals(spu.getStatus())
                    && !selling.computeIfAbsent(merchantId, this::isMerchantSelling)) spu.setStatus(0);
        }
        return products;
    }

    private boolean isMerchantSelling(Long merchantId) {
        if (merchantId == null) return true;
        var result = merchantSales.isSelling(merchantId);
        return result != null && result.getCode() == 200 && Boolean.TRUE.equals(result.getData());
    }

    @Override
    public Spu getSpuById(Long id) {
        Spu spu = spuMapper.selectById(id);
        if (spu == null) throw new BusinessException(ProductErrorCode.PRODUCT_NOT_FOUND);
        return spu;
    }

    @Override
    public ProductDetailVO getProductDetail(Long id) {
        Spu spu = getSpuById(id);
        List<Sku> skus = getSkusBySpuId(id);
        return toProductDetailVO(spu, skus);
    }

    @Override
    public ProductDetailVO getPublishedProductDetail(Long id) {
        Spu spu = getSpuById(id);
        if (!Integer.valueOf(1).equals(spu.getStatus()) || !isMerchantSelling(spu.getMerchantId())) {
            throw new BusinessException(ProductErrorCode.PRODUCT_NOT_FOUND);
        }
        ProductDetailVO detail = toProductDetailVO(spu, getSkusBySpuId(id));
        if (StringUtils.hasText(spu.getDetail())) {
            detail.getSpu().setDetail(Jsoup.clean(spu.getDetail(), "https://store.invalid/", PRODUCT_DETAIL_HTML,
                    new Document.OutputSettings().prettyPrint(false)));
        }
        return detail;
    }

    @Override
    @Transactional
    public Spu createProduct(CreateProductRequest request) {
        return createProduct(request, null);
    }

    @Override
    @Transactional
    public Spu createProduct(CreateProductRequest request, Long merchantId) {
        Spu spu = new Spu();
        spu.setName(request.getSpu().getName());
        spu.setCategoryId(request.getSpu().getCategoryId());
        spu.setBrandId(request.getSpu().getBrandId());
        spu.setDescription(request.getSpu().getDescription());
        spu.setMainImage(normalizeObjectReference(request.getSpu().getMainImage()));
        spu.setImages(normalizeImageList(request.getSpu().getImages()));
        spu.setDetail(request.getSpu().getDetail());
        spu.setMerchantId(merchantId);

        spu.setId(SnowflakeUtils.nextId());
        spuMapper.insert(spu);

        if (request.getSkus() != null) {
            for (CreateProductRequest.SkuRequest sr : request.getSkus()) {
                Sku sku = new Sku();
                sku.setId(SnowflakeUtils.nextId());
                sku.setSpuId(spu.getId());
                sku.setName(sr.getName());
                sku.setSpec(sr.getSpec());
                if (sr.getPrice() != null && !sr.getPrice().isEmpty()) {
                    try {
                        sku.setPrice(new java.math.BigDecimal(sr.getPrice()));
                    } catch (NumberFormatException e) {
                        throw new BusinessException(ProductErrorCode.INVALID_PRICE_FORMAT);
                    }
                }
                if (sr.getOriginalPrice() != null && !sr.getOriginalPrice().isEmpty()) {
                    try {
                        sku.setOriginalPrice(new java.math.BigDecimal(sr.getOriginalPrice()));
                    } catch (NumberFormatException e) {
                        throw new BusinessException(ProductErrorCode.INVALID_PRICE_FORMAT);
                    }
                }
                sku.setImage(normalizeObjectReference(sr.getImage()));
                skuMapper.insert(sku);

                outboxService.enqueue("product", String.valueOf(spu.getId()), "product-created",
                        new ProductCreatedMessage(spu.getId(), sku.getId()));
            }
        }
        enqueueSearchSync(spu.getId(), ProductSearchSyncMessage.Action.UPSERT);
        return spu;
    }

    @Override
    @Transactional
    public Spu updateSpu(Spu spu) {
        return updateProduct(spu, null);
    }

    @Override
    @Transactional
    public Spu updateProduct(Spu spu, List<CreateProductRequest.SkuRequest> skuRequests) {
        return updateProduct(spu, skuRequests, false);
    }

    @Override
    @Transactional
    public Spu updateProduct(Spu spu, List<CreateProductRequest.SkuRequest> skuRequests, boolean clearBrand) {
        spu.setMainImage(normalizeObjectReference(spu.getMainImage()));
        spu.setImages(normalizeImageList(spu.getImages()));
        spuMapper.updateById(spu);
        if (clearBrand) {
            spuMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<Spu>()
                    .eq(Spu::getId, spu.getId()).set(Spu::getBrandId, null));
        }

        if (skuRequests != null) {
            List<Sku> existingSkus = getSkusBySpuId(spu.getId());
            Map<Long, Sku> skusById = existingSkus.stream()
                    .collect(Collectors.toMap(Sku::getId, Function.identity()));
            List<Long> retainedIds = new ArrayList<>();

            for (CreateProductRequest.SkuRequest request : skuRequests) {
                Sku sku;
                if (request.getId() == null) {
                    sku = new Sku();
                    sku.setId(SnowflakeUtils.nextId());
                    sku.setSpuId(spu.getId());
                } else {
                    sku = skusById.get(request.getId());
                    if (sku == null) {
                        throw new BusinessException(ProductErrorCode.SKU_NOT_FOUND);
                    }
                    retainedIds.add(sku.getId());
                }
                sku.setName(request.getName());
                sku.setSpec(request.getSpec());
                sku.setPrice(parsePrice(request.getPrice()));
                sku.setOriginalPrice(parseOptionalPrice(request.getOriginalPrice()));
                sku.setImage(normalizeObjectReference(request.getImage()));

                if (request.getId() == null) {
                    skuMapper.insert(sku);
                    outboxService.enqueue("product", String.valueOf(spu.getId()), "product-created",
                            new ProductCreatedMessage(spu.getId(), sku.getId()));
                } else if (request.shouldClearOriginalPrice()) {
                    skuMapper.update(sku, new LambdaUpdateWrapper<Sku>()
                            .eq(Sku::getId, sku.getId())
                            .eq(Sku::getSpuId, spu.getId())
                            .set(Sku::getOriginalPrice, null));
                } else {
                    skuMapper.updateById(sku);
                }
            }

            existingSkus.stream()
                    .filter(existing -> !retainedIds.contains(existing.getId()))
                    .forEach(existing -> skuMapper.deleteById(existing.getId()));
        }

        enqueueSearchSync(spu.getId(), ProductSearchSyncMessage.Action.UPSERT);
        return spu;
    }

    private BigDecimal parsePrice(String value) {
        if (value == null || value.isEmpty()) return null;
        try {
            return new BigDecimal(value);
        } catch (NumberFormatException e) {
            throw new BusinessException(ProductErrorCode.INVALID_PRICE_FORMAT);
        }
    }

    private BigDecimal parseOptionalPrice(String value) {
        return value == null || value.isEmpty() ? null : parsePrice(value);
    }

    @Override
    public SpuVO toSpuVO(Spu spu) {
        return toSpuVO(spu, getSkusBySpuId(spu.getId()));
    }

    @Override
    public List<RecommendationProduct> recommendationProducts(RecommendationProduct.Query query) {
        Map<Long, Spu> products = new LinkedHashMap<>();
        getSpusByIds(query.ids()).stream().filter(spu -> Integer.valueOf(1).equals(spu.getStatus()))
                .forEach(spu -> products.put(spu.getId(), spu));
        for (Long categoryId : query.categoryIds()) {
            recommendationPage(categoryId, 1, 24).forEach(spu -> products.putIfAbsent(spu.getId(), spu));
        }
        if (query.includeLatest()) {
            recommendationPage(null, Math.max(1, query.latestPage()), RecommendationProduct.LATEST_BATCH_SIZE).forEach(spu -> products.putIfAbsent(spu.getId(), spu));
        }
        if (products.isEmpty()) return List.of();

        Map<Long, List<Sku>> skusBySpu = skuMapper.selectList(new LambdaQueryWrapper<Sku>()
                        .in(Sku::getSpuId, products.keySet())).stream()
                .collect(Collectors.groupingBy(Sku::getSpuId));
        return products.values().stream().map(spu -> {
            List<Sku> skus = skusBySpu.getOrDefault(spu.getId(), List.of());
            SpuVO vo = toSpuVO(spu, skus);
            return new RecommendationProduct(vo.getId(), vo.getCategoryId(), vo.getBrandId(), vo.getName(),
                    vo.getDescription(), vo.getMainImage(), vo.getMinPrice(), vo.getMaxPrice(), vo.getReviewCount(),
                    skus.stream().map(Sku::getId).toList());
        }).toList();
    }

    private List<Spu> recommendationPage(Long categoryId, int page, int size) {
        return spuMapper.selectPage(new Page<Spu>(page, size, false), new LambdaQueryWrapper<Spu>()
                .eq(Spu::getStatus, 1).eq(categoryId != null, Spu::getCategoryId, categoryId)
                .orderByDesc(Spu::getCreatedAt, Spu::getId)).getRecords();
    }

    private SpuVO toSpuVO(Spu spu, List<Sku> skus) {
        SpuVO vo = new SpuVO();
        vo.setId(spu.getId());
        vo.setName(spu.getName());
        vo.setCategoryId(spu.getCategoryId());
        vo.setBrandId(spu.getBrandId());
        vo.setMerchantId(spu.getMerchantId());
        vo.setDescription(spu.getDescription());
        vo.setMainImage(normalizeObjectReference(spu.getMainImage()));
        vo.setImages(normalizeImageList(spu.getImages()));
        vo.setDetail(spu.getDetail());
        vo.setStatus(spu.getStatus());
        vo.setAvgRating(spu.getAvgRating());
        vo.setReviewCount(spu.getReviewCount());
        vo.setCreatedAt(spu.getCreatedAt());

        if (skus != null && !skus.isEmpty()) {
            BigDecimal min = null, max = null;
            for (Sku sku : skus) {
                BigDecimal price = sku.getPrice();
                if (price == null) continue;
                if (min == null || price.compareTo(min) < 0) min = price;
                if (max == null || price.compareTo(max) > 0) max = price;
            }
            vo.setMinPrice(min);
            vo.setMaxPrice(max);
        }
        return vo;
    }

    @Transactional
    @Override
    public void updateStatus(Long id, Integer status) {
        Spu spu = getSpuById(id);
        if (Integer.valueOf(1).equals(status) && spu.getMerchantId() != null) {
            spu = lockSpu(id);
            if (spu == null) throw new BusinessException(ProductErrorCode.PRODUCT_NOT_FOUND);
            if (!isMerchantSelling(spu.getMerchantId())) {
                throw new BusinessException(ProductErrorCode.MERCHANT_NOT_SELLING);
            }
        }
        spu.setStatus(status);
        spuMapper.updateById(spu);
        enqueueSearchSync(spu.getId(), ProductSearchSyncMessage.Action.UPSERT);
    }

    @Override
    public boolean isSkuMerchantSelling(Long skuId) {
        Sku sku = skuMapper.selectById(skuId);
        if (sku == null) return false;
        Spu spu = spuMapper.selectById(sku.getSpuId());
        return spu != null && isMerchantSelling(spu.getMerchantId());
    }

    @Override
    @Transactional
    public void unpublishMerchantProducts(Long merchantId) {
        List<Spu> products = spuMapper.selectList(new LambdaQueryWrapper<Spu>()
                .select(Spu::getId).eq(Spu::getMerchantId, merchantId).orderByAsc(Spu::getId));
        for (Spu product : products) {
            Spu spu = lockSpu(product.getId());
            if (spu == null || !Integer.valueOf(1).equals(spu.getStatus())) continue;
            int changed = spuMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<Spu>()
                    .eq(Spu::getId, spu.getId()).eq(Spu::getMerchantId, merchantId).eq(Spu::getStatus, 1).set(Spu::getStatus, 0));
            if (changed > 0) enqueueSearchSync(spu.getId(), ProductSearchSyncMessage.Action.UPSERT);
        }
    }

    private Spu lockSpu(Long id) {
        return spuMapper.selectOne(new LambdaQueryWrapper<Spu>().eq(Spu::getId, id).last("FOR UPDATE"));
    }

    private ProductDetailVO toProductDetailVO(Spu spu, List<Sku> skus) {
        List<SkuVO> skuVOs = new ArrayList<>();
        if (skus != null) {
            for (Sku sku : skus) {
                SkuVO vo = new SkuVO();
                vo.setId(sku.getId());
                vo.setSpuId(sku.getSpuId());
                vo.setName(sku.getName());
                vo.setSpec(sku.getSpec());
                vo.setPrice(sku.getPrice());
                vo.setOriginalPrice(sku.getOriginalPrice());
                vo.setImage(sku.getImage());
                skuVOs.add(vo);
            }
        }

        ProductDetailVO vo = new ProductDetailVO();
        vo.setSpu(toSpuVO(spu));
        vo.setSkus(skuVOs);
        return vo;
    }

    @Transactional
    @Override
    public void deleteSpu(Long id) {
        enqueueSearchSync(id, ProductSearchSyncMessage.Action.DELETE);
        skuMapper.delete(new LambdaQueryWrapper<Sku>().eq(Sku::getSpuId, id));
        spuMapper.deleteById(id);
    }

    private void enqueueSearchSync(Long spuId, ProductSearchSyncMessage.Action action) {
        outboxService.enqueue("product", String.valueOf(spuId), "product-search-sync",
                new ProductSearchSyncMessage(spuId, action));
    }

    @Override
    public List<Sku> getSkusBySpuId(Long spuId) {
        return skuMapper.selectList(
                new LambdaQueryWrapper<Sku>().eq(Sku::getSpuId, spuId));
    }

    @Override
    public List<Sku> getSkusByIds(List<Long> ids) {
        if (ids == null || ids.isEmpty()) return List.of();
        return skuMapper.selectBatchIds(ids);
    }

    @Override
    public List<Long> getSpuIdsByMerchant(Long merchantId) {
        List<Spu> spus = spuMapper.selectList(
                new LambdaQueryWrapper<Spu>().eq(Spu::getMerchantId, merchantId));
        return spus.stream().map(Spu::getId).collect(java.util.stream.Collectors.toList());
    }

    @Override
    public List<Long> getSkuIdsByMerchant(Long merchantId) {
        List<Long> spuIds = getSpuIdsByMerchant(merchantId);
        if (spuIds.isEmpty()) {
            return List.of();
        }
        return skuMapper.selectList(new LambdaQueryWrapper<Sku>().in(Sku::getSpuId, spuIds))
                .stream()
                .map(Sku::getId)
                .toList();
    }

    public long countAll() {
        return spuMapper.selectCount(new LambdaQueryWrapper<>());
    }

    private String normalizeImageList(String images) {
        // 历史数据里可能混入了预签名 URL，这里统一提取对象名，避免前端持久化整段临时地址。
        if (!StringUtils.hasText(images) || !images.contains("http")) {
            return images;
        }
        String normalized = images;
        int start = 0;
        while (start < normalized.length()) {
            int httpIndex = normalized.indexOf("http", start);
            if (httpIndex < 0) {
                break;
            }
            int end = findImageReferenceEnd(normalized, httpIndex);
            String candidate = normalized.substring(httpIndex, end);
            String replacement = normalizeObjectReference(candidate);
            normalized = normalized.substring(0, httpIndex) + replacement + normalized.substring(end);
            start = httpIndex + replacement.length();
        }
        return normalized;
    }

    private int findImageReferenceEnd(String text, int start) {
        int quote = text.indexOf('"', start);
        int apostrophe = text.indexOf('\'', start);
        int comma = text.indexOf(',', start);
        int bracket = text.indexOf(']', start);
        int end = text.length();
        for (int idx : new int[]{quote, apostrophe, comma, bracket}) {
            if (idx >= 0 && idx < end) {
                end = idx;
            }
        }
        return end;
    }

    private String normalizeObjectReference(String value) {
        // 新数据直接存对象名；如果传入的是完整 URL，则降级提取最后一段对象名。
        if (!StringUtils.hasText(value)) {
            return value;
        }
        String trimmed = value.trim();
        if (!trimmed.startsWith("http://") && !trimmed.startsWith("https://")) {
            return trimmed;
        }
        try {
            String path = UriComponentsBuilder.fromUriString(trimmed).build().getPath();
            if (!StringUtils.hasText(path)) {
                return trimmed;
            }
            int lastSlash = path.lastIndexOf('/');
            if (lastSlash < 0 || lastSlash == path.length() - 1) {
                return trimmed;
            }
            String objectName = path.substring(lastSlash + 1);
            if (objectName.toLowerCase(Locale.ROOT).contains("%")) {
                return trimmed;
            }
            return objectName;
        } catch (Exception ignored) {
            return trimmed;
        }
    }
}

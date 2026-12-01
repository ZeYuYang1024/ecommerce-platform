package com.ecommerce.seckill.client;

import com.ecommerce.common.result.Result;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;

@FeignClient(name = "ecommerce-product")
public interface ProductSalesClient {
    @GetMapping("/api/v1/internal/products/skus/{skuId}/selling-merchant")
    Result<Boolean> isSkuMerchantSelling(@PathVariable("skuId") Long skuId);
}

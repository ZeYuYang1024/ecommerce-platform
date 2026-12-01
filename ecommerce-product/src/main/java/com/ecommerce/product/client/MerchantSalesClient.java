package com.ecommerce.product.client;

import com.ecommerce.common.result.Result;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;

@FeignClient(name = "ecommerce-merchant")
public interface MerchantSalesClient {
    @GetMapping("/api/v1/internal/merchants/{id}/selling")
    Result<Boolean> isSelling(@PathVariable("id") Long id);
}

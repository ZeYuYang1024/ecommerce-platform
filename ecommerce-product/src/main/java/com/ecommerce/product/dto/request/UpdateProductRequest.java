package com.ecommerce.product.dto.request;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.util.List;

@Data
public class UpdateProductRequest {
    @NotBlank(message = "商品名称不能为空")
    private String name;
    @NotNull(message = "categoryId is required")
    private Long categoryId;
    private Long brandId;
    private boolean clearBrand;
    private String description;
    private String mainImage;
    private String images;
    private String detail;

    @Valid
    @Size(min = 1, message = "商品至少需要一个 SKU")
    private List<CreateProductRequest.SkuRequest> skus;
}

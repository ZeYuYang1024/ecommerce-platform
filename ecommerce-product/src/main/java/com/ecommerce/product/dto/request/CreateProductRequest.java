package com.ecommerce.product.dto.request;

import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.AccessLevel;
import lombok.Data;
import lombok.Getter;
import lombok.Setter;

import java.util.List;

@Data
public class CreateProductRequest {
    @Valid
    @NotNull
    private SpuRequest spu;

    @Valid
    private List<SkuRequest> skus;

    @Data
    public static class SpuRequest {
        @NotBlank(message = "商品名称不能为空")
        private String name;
        @NotNull(message = "categoryId is required")
        private Long categoryId;
        private Long brandId;
        private String description;
        private String mainImage;
        private String images;
        private String detail;
    }

    @Data
    public static class SkuRequest {
        private Long id;
        private String name;
        private String spec;
        private String price;
        private String originalPrice;
        private String image;

        @Getter(AccessLevel.NONE)
        @Setter(AccessLevel.NONE)
        private boolean originalPriceSpecified;

        @JsonSetter(nulls = Nulls.SET)
        public void setOriginalPrice(String originalPrice) {
            this.originalPrice = originalPrice;
            this.originalPriceSpecified = true;
        }

        public boolean shouldClearOriginalPrice() {
            return originalPriceSpecified && originalPrice == null;
        }
    }
}

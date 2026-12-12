package com.ecommerce.common.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.Data;

import java.math.BigDecimal;

@Data
public class SkuBatchVO {
    private Long skuId;
    private String skuName;
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private String spec;
    private Long spuId;
    private String spuName;
    private BigDecimal price;
    private String image;
    private Long merchantId;
    private Integer spuStatus;
}

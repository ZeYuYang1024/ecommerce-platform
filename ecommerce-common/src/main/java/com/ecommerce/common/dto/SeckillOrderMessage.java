package com.ecommerce.common.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.math.BigDecimal;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class SeckillOrderMessage implements Serializable {
    private static final long serialVersionUID = 1L;

    private String orderNo;
    private String clientRequestId;
    private String checkoutFingerprint;
    private Long itemId;
    private Long userId;
    private Long skuId;
    private Long spuId;
    private Long merchantId;
    private String itemName;
    private BigDecimal seckillPrice;
    private String receiverName;
    private String receiverPhone;
    private String receiverAddress;
}

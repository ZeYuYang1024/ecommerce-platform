package com.ecommerce.common.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class SeckillStockReleaseMessage implements Serializable {
    private static final long serialVersionUID = 1L;

    public static final String TOPIC = "seckill-stock-release";

    private Long itemId;
    private String orderNo;
}
